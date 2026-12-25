package cz.dusanrychnovsky.myteacollection.scraper.modes.index

import cz.dusanrychnovsky.myteacollection.scraper.domain.TeaIndexEntry
import cz.dusanrychnovsky.myteacollection.scraper.notifications.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.{HttpError, ParseError}

import zio.*
import zio.http.{Client, URL}

import java.nio.file.Path

def runIndexMode(
  url: URL,
  workDir: Path,
  notificationsEnabled: Boolean
): ZIO[
  Client,
  HttpError | ParseError | UnsupportedIndexVendorError | StateError | NotificationConfigError |
    MailError,
  Unit
] =
  runIndexMode(url, workDir, notificationsEnabled, sendGmailNotification)

private[index] def runIndexMode(
  url: URL,
  workDir: Path,
  notificationsEnabled: Boolean,
  send: (GmailConfig, TeaIndexEntry) => IO[MailError, Unit]
): ZIO[
  Client,
  HttpError | ParseError | UnsupportedIndexVendorError | StateError | NotificationConfigError |
    MailError,
  Unit
] =
  for
    notification <-
      if notificationsEnabled then loadGmailConfig.map(Some(_)) else ZIO.succeed(None)
    _ <- withSeenTeas[
      Client,
      HttpError | ParseError | UnsupportedIndexVendorError | StateError | MailError,
      Unit
    ](workDir) { (seen, checkpoint) =>
      for
        fresh <- scrapeIndex(url, seen)
        _ <- ZIO.foreachDiscard(fresh) { tea =>
          val sendNotification: IO[MailError, Unit] = notification match
            case None         => ZIO.unit
            case Some(config) => send(config, tea)
          sendNotification.flatMap[Any, MailError | StateError, Unit] { _ =>
            Console.printLine(s"${tea.title.value} ${tea.url.encode}").orDie *> checkpoint(tea.url)
          }
        }
      yield ()
    }
  yield ()
