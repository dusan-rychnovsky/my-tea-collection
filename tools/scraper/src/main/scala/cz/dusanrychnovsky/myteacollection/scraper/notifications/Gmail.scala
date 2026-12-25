package cz.dusanrychnovsky.myteacollection.scraper.notifications

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError
import cz.dusanrychnovsky.myteacollection.scraper.domain.TeaIndexEntry

import jakarta.mail.{AuthenticationFailedException, Message, Session}
import jakarta.mail.internet.{InternetAddress, MimeMessage}
import org.jsoup.nodes.Element
import zio.*
import zio.http.URL

import java.util.{Date, Properties}
import scala.util.{Try, Using}

final case class GmailConfig(address: String, appPassword: Config.Secret, recipients: ::[String])

final case class NotificationConfigError(reason: String) extends ScraperError:
  def message: String = s"notification configuration error: $reason"

final case class MailError(url: URL, reason: String) extends ScraperError:
  def message: String = s"email notification failed for ${url.encode}: $reason"

private def parseEmailAddress(raw: String, key: String): Either[NotificationConfigError, String] =
  for
    _ <- Either.cond(
      raw.trim.nonEmpty && !raw.exists(character => character == '\r' || character == '\n'),
      (),
      NotificationConfigError(s"$key must contain one valid email address")
    )
    address <- Try {
      val parsed = new InternetAddress(raw.trim, true)
      parsed.validate()
      parsed
    }.toEither.left.map(_ =>
      NotificationConfigError(s"$key must contain one valid email address")
    )
    _ <- Either.cond(
      !address.isGroup,
      (),
      NotificationConfigError(s"$key must contain one valid email address")
    )
  yield address.getAddress

private def parseRecipients(raw: String): Either[NotificationConfigError, ::[String]] =
  raw.split(",", -1).toList
    .foldLeft[Either[NotificationConfigError, List[String]]](Right(Nil)) { (result, value) =>
      for
        addresses <- result
        address   <- parseEmailAddress(value, "TEA_NOTIFY_TO")
      yield address :: addresses
    }.flatMap { addresses =>
      addresses.reverse.distinct match
        case head :: tail => Right(new ::(head, tail))
        case Nil =>
          Left(NotificationConfigError("TEA_NOTIFY_TO must contain at least one email address"))
    }

def loadGmailConfig: IO[NotificationConfigError, GmailConfig] =
  val values =
    for
      address    <- ZIO.config(Config.string("TEA_GMAIL_ADDRESS"))
      password   <- ZIO.config(Config.secret("TEA_GMAIL_APP_PASSWORD"))
      recipients <- ZIO.config(Config.string("TEA_NOTIFY_TO"))
    yield (address, password, recipients)
  values.mapError(error => NotificationConfigError(error.toString)).flatMap {
    case (rawAddress, rawPassword, rawRecipients) =>
      ZIO.fromEither {
        for
          address    <- parseEmailAddress(rawAddress, "TEA_GMAIL_ADDRESS")
          recipients <- parseRecipients(rawRecipients)
          password = rawPassword.stringValue.filterNot(_.isWhitespace)
          _ <- Either.cond(
            password.nonEmpty,
            (),
            NotificationConfigError("TEA_GMAIL_APP_PASSWORD must not be empty")
          )
        yield GmailConfig(address, Config.Secret(password), recipients)
      }
  }

private[notifications] def smtpProperties(host: String, port: Int): Properties =
  val properties = new Properties()
  properties.setProperty("mail.smtp.host", host)
  properties.setProperty("mail.smtp.port", port.toString)
  properties.setProperty("mail.smtp.auth", "true")
  properties.setProperty("mail.smtp.starttls.enable", "true")
  properties.setProperty("mail.smtp.starttls.required", "true")
  properties.setProperty("mail.smtp.ssl.checkserveridentity", "true")
  properties.setProperty("mail.smtp.connectiontimeout", "10000")
  properties.setProperty("mail.smtp.timeout", "10000")
  properties.setProperty("mail.smtp.writetimeout", "10000")
  properties

def sendGmailNotification(config: GmailConfig, tea: TeaIndexEntry): IO[MailError, Unit] =
  sendGmailNotification(config, tea, smtpProperties("smtp.gmail.com", 587))

private[notifications] def sendGmailNotification(
  config: GmailConfig,
  tea: TeaIndexEntry,
  properties: Properties
): IO[MailError, Unit] =
  ZIO.attemptBlocking {
    val session = Session.getInstance(properties)
    val message = new MimeMessage(session)
    message.setFrom(new InternetAddress(config.address, "My Tea Collection", "UTF-8"))
    message.setSubject(s"Meetea: ${tea.title.value}", "UTF-8")
    val content = new Element("body")
    content.appendElement("p").text("Hi,")
    content.appendElement("p")
      .appendText("just letting you know that Meetea just published a new tea: ")
      .appendChild(new Element("a").attr("href", tea.url.encode).text(tea.title.value))
      .appendText(".")
    val signature = content.appendElement("p").appendText("Kind regards,")
    signature.appendElement("br")
    signature.appendText("Du\u0161an")
    message.setContent(content.outerHtml, "text/html; charset=UTF-8")
    message.setSentDate(new Date())
    Using.resource(session.getTransport("smtp")) { transport =>
      transport.connect(config.address, config.appPassword.stringValue)
      config.recipients.foreach { recipient =>
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient))
        message.saveChanges()
        transport.sendMessage(message, message.getAllRecipients)
      }
    }
  }.mapError {
    case _: AuthenticationFailedException =>
      MailError(tea.url, "Gmail authentication failed; check the account and app password")
    case error => MailError(tea.url, s"SMTP delivery failed: ${error.getMessage}")
  }
