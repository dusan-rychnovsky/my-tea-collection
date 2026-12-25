package cz.dusanrychnovsky.myteacollection.scraper.notifications

import cz.dusanrychnovsky.myteacollection.scraper.domain.{TeaIndexEntry, Title}

import com.icegreen.greenmail.util.{GreenMail, ServerSetup}
import jakarta.mail.internet.InternetAddress
import org.jsoup.Jsoup
import zio.*
import zio.http.URL
import zio.test.*
import zio.test.TestAspect.*

import java.util.Properties
import java.io.{BufferedReader, InputStreamReader, OutputStreamWriter, PrintWriter}
import java.net.{InetAddress, ServerSocket}
import java.nio.charset.StandardCharsets.UTF_8
import scala.jdk.CollectionConverters.*

object GmailSpec extends ZIOSpecDefault:

  private val sender    = "sender@example.com"
  private val recipient = "recipient@example.com"
  private val friend    = "friend@example.com"
  private val password  = "abcdefghijklmnop"
  private val url       = URL.decode("https://store.meetea.cz/shu-puer/new-tea/").toOption.get
  private val tea       = TeaIndexEntry(Title("Old Fashioned 2023"), url)
  private val settings = Map(
    "TEA_GMAIL_ADDRESS"      -> sender,
    "TEA_GMAIL_APP_PASSWORD" -> password,
    "TEA_NOTIFY_TO"          -> recipient
  )

  private def configured(values: Map[String, String]): IO[NotificationConfigError, GmailConfig] =
    loadGmailConfig.provide(Runtime.setConfigProvider(ConfigProvider.fromMap(values)))

  private def smtpServer(startTls: Boolean = true): ZIO[Scope, Throwable, GreenMail] =
    ZIO.acquireRelease(
      ZIO.attemptBlocking {
        val setup = new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP)
          .setStartTlsEnabled(startTls)
        val server = new GreenMail(setup)
        server.setUser(sender, sender, password)
        server.setUser(recipient, recipient, password)
        server.setUser(friend, friend, password)
        server.start()
        server
      }
    )(server => ZIO.attemptBlocking(server.stop()).orDie)

  private def trustedTestProperties(server: GreenMail): Properties =
    val properties = smtpProperties("127.0.0.1", server.getSmtp.getPort)
    // GreenMail's bundled certificate is self-signed and not issued for localhost.
    properties.setProperty("mail.smtp.ssl.trust", "127.0.0.1")
    properties.setProperty("mail.smtp.ssl.checkserveridentity", "false")
    properties

  def spec = suite("Gmail notifications")(
    test("loads the configured recipients and normalizes the app password") {
      configured(settings.updated("TEA_GMAIL_APP_PASSWORD", "abcd efgh ijkl mnop")).map { config =>
        assertTrue(
          config.address == sender,
          config.recipients == List(recipient),
          config.appPassword.stringValue == password,
          !config.toString.contains(password)
        )
      }
    },
    test("loads distinct comma-separated recipients in order") {
      configured(settings.updated("TEA_NOTIFY_TO", s" $recipient , $friend, $recipient ")).map(
        config => assertTrue(config.recipients == List(recipient, friend))
      )
    },
    test("rejects missing recipients instead of defaulting to the sender") {
      configured(settings - "TEA_NOTIFY_TO").flip.map(error =>
        assertTrue(error.reason.contains("TEA_NOTIFY_TO"), !error.message.contains(password))
      )
    },
    test("rejects missing and malformed configuration without exposing the password") {
      val cases = List(
        Map.empty[String, String]                               -> "TEA_GMAIL_ADDRESS",
        Map("TEA_GMAIL_ADDRESS" -> sender)                      -> "TEA_GMAIL_APP_PASSWORD",
        settings.updated("TEA_GMAIL_ADDRESS", "not an address") -> "TEA_GMAIL_ADDRESS",
        settings.updated("TEA_GMAIL_ADDRESS", "Group: sender@example.com;") -> "TEA_GMAIL_ADDRESS",
        settings.updated("TEA_NOTIFY_TO", "Group: recipient@example.com;")  -> "TEA_NOTIFY_TO",
        settings.updated("TEA_NOTIFY_TO", "bad\r\nBcc: other@example.com")  -> "TEA_NOTIFY_TO",
        settings.updated("TEA_NOTIFY_TO", "")                               -> "TEA_NOTIFY_TO",
        settings.updated("TEA_NOTIFY_TO", "   ")                            -> "TEA_NOTIFY_TO",
        settings.updated("TEA_NOTIFY_TO", s"$recipient,")                   -> "TEA_NOTIFY_TO",
        settings.updated("TEA_NOTIFY_TO", s"$recipient,, $friend")          -> "TEA_NOTIFY_TO",
        settings.updated("TEA_NOTIFY_TO", s"$recipient,not an address")     -> "TEA_NOTIFY_TO",
        settings.updated("TEA_GMAIL_APP_PASSWORD", "   ") -> "TEA_GMAIL_APP_PASSWORD"
      )
      ZIO.foreach(cases) { (values, key) =>
        configured(values).flip.map(error =>
          assertTrue(error.reason.contains(key), !error.message.contains(password))
        )
      }.map(_.reduce(_ && _))
    },
    test("sends the requested subject and HTML message with the titled tea link") {
      ZIO.scoped {
        for
          server   <- smtpServer()
          config   <- configured(settings)
          _        <- sendGmailNotification(config, tea, trustedTestProperties(server))
          messages <- ZIO.attemptBlocking(server.getReceivedMessages.toList)
          message <-
            ZIO.fromOption(messages.headOption).orElseFail(new AssertionError("No email received"))
          body <- ZIO.attemptBlocking(message.getContent.toString)
          document   = Jsoup.parse(body)
          paragraphs = document.select("body > p").asScala.toList
          links      = document.select("a").asScala.toList
        yield assertTrue(
          messages.size == 1,
          message.getFrom.toList.collect { case address: InternetAddress =>
            address.getAddress
          } == List(sender),
          message.getAllRecipients.toList.collect { case address: InternetAddress =>
            address.getAddress
          } == List(recipient),
          message.getSubject == "Meetea: Old Fashioned 2023",
          message.isMimeType("text/html"),
          paragraphs.map(_.text) == List(
            "Hi,",
            "just letting you know that Meetea just published a new tea: Old Fashioned 2023.",
            "Kind regards, Du\u0161an"
          ),
          links.map(_.text) == List("Old Fashioned 2023"),
          links.map(_.attr("href")) == List(url.encode),
          document.select("br").size == 1
        )
      }
    },
    test("sends separate private emails to every configured recipient") {
      ZIO.scoped {
        for
          server   <- smtpServer()
          config   <- configured(settings.updated("TEA_NOTIFY_TO", s"$recipient,$friend"))
          _        <- sendGmailNotification(config, tea, trustedTestProperties(server))
          messages <- ZIO.attemptBlocking(server.getReceivedMessages.toList)
          addressed = messages.map(_.getAllRecipients.toList.collect {
            case address: InternetAddress => address.getAddress
          })
        yield assertTrue(
          messages.size == 2,
          addressed.toSet == Set(List(recipient), List(friend)),
          messages.forall(_.getSubject == "Meetea: Old Fashioned 2023")
        )
      }
    },
    test("fails when a later SMTP submission is rejected after an earlier one succeeded") {
      ZIO.scoped {
        for
          server <- ZIO.acquireRelease(ZIO.attemptBlocking {
            val socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
            socket.setSoTimeout(5000)
            socket
          })(server => ZIO.attemptBlocking(server.close()).orDie)
          receiver <- ZIO.attemptBlocking {
            val socket = server.accept()
            try
              socket.setSoTimeout(5000)
              val reader = new BufferedReader(new InputStreamReader(socket.getInputStream, UTF_8))
              val writer = new PrintWriter(new OutputStreamWriter(socket.getOutputStream, UTF_8))
              def reply(value: String): Unit =
                writer.write(value + "\r\n")
                writer.flush()
              var accepted = 0
              var inData   = false
              var running  = true
              reply("220 localhost test SMTP")
              while running do
                val line = reader.readLine()
                if line == null then running = false
                else if inData then
                  if line == "." then
                    accepted += 1
                    inData = false
                    reply("250 accepted")
                else if line.startsWith("EHLO ") || line.startsWith("HELO ") then
                  reply("250 localhost")
                else if line.startsWith("MAIL FROM:") || line == "RSET" then
                  reply("250 OK")
                else if line.startsWith("RCPT TO:") then
                  reply(if accepted == 0 then "250 OK" else "550 recipient rejected")
                else if line == "DATA" then
                  inData = true
                  reply("354 send data")
                else if line == "QUIT" then
                  reply("221 goodbye")
                  running = false
                else reply("500 unexpected command")
              accepted
            finally socket.close()
          }.forkScoped
          config <- configured(settings.updated("TEA_NOTIFY_TO", s"$recipient,$friend"))
          properties = smtpProperties("127.0.0.1", server.getLocalPort)
          _          = properties.setProperty("mail.smtp.auth", "false")
          _          = properties.setProperty("mail.smtp.starttls.enable", "false")
          _          = properties.setProperty("mail.smtp.starttls.required", "false")
          error    <- sendGmailNotification(config, tea, properties).flip
          accepted <- receiver.join
        yield assertTrue(
          accepted == 1,
          error.url == url,
          error.reason.contains("SMTP delivery failed")
        )
      }
    },
    test("escapes tea titles and URLs in HTML while preserving the Unicode subject") {
      val special = TeaIndexEntry(
        Title("\u010Caj & <Limited> \"2023\""),
        URL.decode("https://store.meetea.cz/shu-puer/special/?a=1&b=%22quoted%22").toOption.get
      )
      ZIO.scoped {
        for
          server   <- smtpServer()
          config   <- configured(settings)
          _        <- sendGmailNotification(config, special, trustedTestProperties(server))
          messages <- ZIO.attemptBlocking(server.getReceivedMessages.toList)
          message <- ZIO.fromOption(messages.headOption)
            .orElseFail(new AssertionError("No email received"))
          body <- ZIO.attemptBlocking(message.getContent.toString)
          document = Jsoup.parse(body)
          links    = document.select("a").asScala.toList
        yield assertTrue(
          message.getSubject == s"Meetea: ${special.title.value}",
          links.map(_.text) == List(special.title.value),
          links.map(_.attr("href")) == List(special.url.encode),
          document.select("limited").isEmpty
        )
      }
    },
    test("reports authentication failures without sending or exposing the password") {
      ZIO.scoped {
        for
          server   <- smtpServer()
          config   <- configured(settings.updated("TEA_GMAIL_APP_PASSWORD", "wrong-password"))
          error    <- sendGmailNotification(config, tea, trustedTestProperties(server)).flip
          messages <- ZIO.attemptBlocking(server.getReceivedMessages.toList)
        yield assertTrue(
          error.url == url,
          error.reason.contains("authentication failed"),
          !error.message.contains("wrong-password"),
          messages.isEmpty
        )
      }
    },
    test("rejects untrusted SMTP certificates") {
      ZIO.scoped {
        for
          server <- smtpServer()
          config <- configured(settings)
          error <- sendGmailNotification(
            config,
            tea,
            smtpProperties("127.0.0.1", server.getSmtp.getPort)
          ).flip
          messages <- ZIO.attemptBlocking(server.getReceivedMessages.toList)
        yield assertTrue(error.reason.contains("SMTP delivery failed"), messages.isEmpty)
      }
    },
    test("verifies the SMTP hostname even when the certificate is trusted") {
      ZIO.scoped {
        for
          server <- smtpServer()
          config <- configured(settings)
          properties = smtpProperties("127.0.0.1", server.getSmtp.getPort)
          _          = properties.setProperty("mail.smtp.ssl.trust", "127.0.0.1")
          error    <- sendGmailNotification(config, tea, properties).flip
          messages <- ZIO.attemptBlocking(server.getReceivedMessages.toList)
        yield assertTrue(error.reason.contains("SMTP delivery failed"), messages.isEmpty)
      }
    },
    test("does not fall back to plaintext when STARTTLS is unavailable") {
      ZIO.scoped {
        for
          server   <- smtpServer(startTls = false)
          config   <- configured(settings)
          error    <- sendGmailNotification(config, tea, trustedTestProperties(server)).flip
          messages <- ZIO.attemptBlocking(server.getReceivedMessages.toList)
        yield assertTrue(error.reason.contains("STARTTLS"), messages.isEmpty)
      }
    }
  ) @@ withLiveClock
