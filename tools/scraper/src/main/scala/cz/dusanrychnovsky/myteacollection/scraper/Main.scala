package cz.dusanrychnovsky.myteacollection.scraper

import cz.dusanrychnovsky.myteacollection.scraper.parse.*
import cz.dusanrychnovsky.myteacollection.scraper.render.*
import cz.dusanrychnovsky.myteacollection.scraper.modes.batch.*
import cz.dusanrychnovsky.myteacollection.scraper.modes.index.*
import cz.dusanrychnovsky.myteacollection.scraper.modes.tea.*
import cz.dusanrychnovsky.myteacollection.scraper.notifications.*

import zio.*
import zio.http.Client

import java.nio.file.Path

object Main extends ZIOAppDefault:

  def program(
    args: Chunk[String],
    workDir: Path = Path.of(".")
  ): ZIO[
    Client,
    ArgError | HttpError | ParseError | UnsupportedVendorError | IndexError | FileError | BatchError |
      UnsupportedIndexVendorError | StateError | NotificationConfigError | MailError,
    Unit
  ] =
    parseArgs(args).flatMap {
      case CliResult.Parsed(CliArgs.SingleUrl(url, format)) =>
        for
          listing <- scrapeTea(url)
          _       <- Console.printLine(renderTeaInfo(listing.info, format)).orDie
        yield ()
      case CliResult.Parsed(CliArgs.Batch(rootDir)) =>
        scrapeBatch(rootDir)
      case CliResult.Parsed(CliArgs.Index(url, notificationsEnabled)) =>
        runIndexMode(url, workDir, notificationsEnabled)
      case CliResult.Help(usage) =>
        Console.printLine(usage).orDie
    }

  def run =
    for
      args <- getArgs
      _ <- program(args).provide(Client.default.orDie).tapError { err =>
        Console.printLineError(err.message).orDie
      }
    yield ()
