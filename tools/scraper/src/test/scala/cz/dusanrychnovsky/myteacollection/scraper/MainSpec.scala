package cz.dusanrychnovsky.myteacollection.scraper

import cz.dusanrychnovsky.myteacollection.scraper.parse.*
import cz.dusanrychnovsky.myteacollection.scraper.modes.tea.*
import cz.dusanrychnovsky.myteacollection.scraper.modes.index.UnsupportedIndexVendorError
import cz.dusanrychnovsky.myteacollection.scraper.notifications.NotificationConfigError

import zio.*
import zio.http.{Client, TestClient}
import zio.test.*

import java.nio.file.Files
import scala.jdk.CollectionConverters.*

object MainSpec extends ZIOSpecDefault:

  private val rawUrl = "https://meileaf.com/tea/tea-jtic/"

  def spec = suite("Main")(
    suite("program")(
      test("fails with UnsupportedVendorError for an unknown host") {
        Main
          .program(Chunk("https://example.com/foo"))
          .provide(Client.default.orDie)
          .flip
          .map { err =>
            assertTrue(err == UnsupportedVendorError("example.com"))
          }
      },
      test("rejects index mode for vendors that only support tea-page scraping") {
        ZIO.scoped {
          for
            root <-
              ZIO.acquireRelease(ZIO.attemptBlocking(Files.createTempDirectory("scraper-main-"))) {
                root =>
                  ZIO.attemptBlocking {
                    val stream = Files.list(root)
                    val files =
                      try stream.iterator().asScala.toList
                      finally stream.close()
                    files.foreach(path => Files.delete(path))
                    Files.delete(root)
                  }.orDie
              }
            err <- Main.program(Chunk("--index", "https://meileaf.com/teas/"), root)
              .provide(Client.default.orDie)
              .flip
            output <- TestConsole.output
          yield assertTrue(
            err == UnsupportedIndexVendorError("meileaf.com"),
            output.isEmpty
          )
        }
      },
      test("rejects missing notification credentials or recipients before scraping") {
        val cases = List(
          Map.empty[String, String] -> "TEA_GMAIL_ADDRESS",
          Map(
            "TEA_GMAIL_ADDRESS"      -> "sender@example.com",
            "TEA_GMAIL_APP_PASSWORD" -> "abcdefghijklmnop"
          ) -> "TEA_NOTIFY_TO"
        )
        ZIO.foreach(cases) { (settings, missing) =>
          for
            err <- Main.program(Chunk("--index", "https://store.meetea.cz/novinky/", "--notify"))
              .provide(
                TestClient.layer,
                Runtime.setConfigProvider(ConfigProvider.fromMap(settings))
              )
              .flip
            output <- TestConsole.output
          yield assertTrue(
            err match
              case NotificationConfigError(reason) => reason.contains(missing)
              case _                               => false,
            output.isEmpty
          )
        }.map(_.reduce(_ && _))
      },
      test("propagates CLI validation errors for empty args") {
        Main
          .program(Chunk.empty)
          .provide(Client.default.orDie)
          .flip
          .map { err =>
            assertTrue(err match
              case ArgError(reason, _) => reason.contains("<url>")
              case _                   => false
            )
          }
      },
      test("rejects invalid formats before scraping or printing") {
        for
          err <- Main
            .program(Chunk("--format=xml", rawUrl))
            .provide(Client.default.orDie)
            .flip
          output <- TestConsole.output
        yield assertTrue(
          err match
            case ArgError(reason, _) => reason.contains("json") && reason.contains("text")
            case _                   => false,
          output.isEmpty
        )
      },
      test("prints generated help without scraping") {
        for
          parsed <- parseArgs(Chunk("--help"))
          _      <- Main.program(Chunk("--help")).provide(Client.default.orDie)
          output <- TestConsole.output
        yield assertTrue(
          output.size == 1,
          parsed == CliResult.Help(output.mkString.stripSuffix("\n"))
        )
      },
      test("reports unsupported built-in commands explicitly") {
        for
          err    <- Main.program(Chunk("--wizard")).provide(Client.default.orDie).flip
          output <- TestConsole.output
        yield assertTrue(
          err.message.contains("unsupported built-in option"),
          output.isEmpty
        )
      }
    ),
    test("prints the parser's diagnostic and usage to stderr on invalid arguments") {
      for
        expected  <- parseArgs(Chunk.empty).flip
        err       <- Main.run.provide(ZLayer.succeed(ZIOAppArgs(Chunk.empty)), Scope.default).flip
        output    <- TestConsole.output
        outputErr <- TestConsole.outputErr
      yield assertTrue(
        err == expected,
        output.isEmpty,
        outputErr.mkString == s"${expected.message}\n"
      )
    },
    test("prints the notification configuration diagnostic without swallowing the failure") {
      for
        err <- Main.run.provide(
          ZLayer.succeed(ZIOAppArgs(Chunk(
            "--index",
            "https://store.meetea.cz/novinky/",
            "--notify"
          ))),
          Scope.default,
          Runtime.setConfigProvider(ConfigProvider.fromMap(Map.empty[String, String]))
        ).flip
        output    <- TestConsole.output
        outputErr <- TestConsole.outputErr
      yield assertTrue(
        err match
          case error @ NotificationConfigError(reason) =>
            reason.contains("TEA_GMAIL_ADDRESS") &&
            outputErr.mkString == s"${error.message}\n"
          case _ => false,
        output.isEmpty
      )
    }
  )
