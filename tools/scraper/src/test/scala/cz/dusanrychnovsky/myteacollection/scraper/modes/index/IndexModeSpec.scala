package cz.dusanrychnovsky.myteacollection.scraper.modes.index

import cz.dusanrychnovsky.myteacollection.scraper.Main
import cz.dusanrychnovsky.myteacollection.scraper.parse.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meetea.parseMeeteaIndex

import zio.*
import zio.http.*
import zio.test.*
import zio.test.TestAspect.*

import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path as FilePath, StandardOpenOption}
import scala.jdk.CollectionConverters.*

object IndexModeSpec extends ZIOSpecDefault:

  private val rawIndexUrl = "https://store.meetea.cz/novinky/"
  private val nextPageUrl = "https://store.meetea.cz/novinky/strana-2/"
  private val firstTea    = "https://store.meetea.cz/sheng-puer/first/"
  private val secondTea   = "https://store.meetea.cz/bily-caj/second/"
  private val thirdTea    = "https://store.meetea.cz/zluty-caj/third/"
  private val stateName   = ".scraper-seen-teas.txt"

  private def page(urls: List[String], next: Option[String] = None): String =
    val cards = urls.map { url =>
      s"""<div class="product" data-micro="product"><a class="name" href="$url">Tea</a></div>"""
    }.mkString
    val pagination = next.fold("")(url => s"""<a rel="next" href="$url">Next</a>""")
    s"""<html><body><div id="products">$cards</div>$pagination</body></html>"""

  private def response(html: String): Response = Response(body = Body.fromString(html))

  private def respond(
    rawUrl: String,
    result: UIO[Response],
    requests: Ref[List[String]]
  ): URIO[TestClient, Unit] =
    TestClient.addRoute(
      RoutePattern(Method.GET, URL.decode(rawUrl).toOption.get.path) ->
        handler(requests.update(_ :+ rawUrl) *> result)
    )

  private def temporaryRoot: ZIO[Scope, Throwable, FilePath] =
    ZIO.acquireRelease(ZIO.attemptBlocking(Files.createTempDirectory("scraper index "))) { root =>
      ZIO.attemptBlocking {
        val stream = Files.walk(root)
        val paths =
          try stream.iterator().asScala.toList
          finally stream.close()
        paths.sortBy(_.getNameCount).reverse.foreach(path => Files.delete(path))
      }.orDie
    }

  private def read(path: FilePath): Task[String] =
    ZIO.attemptBlocking(Files.readString(path, UTF_8))

  private def write(path: FilePath, content: String): Task[Unit] =
    ZIO.attemptBlocking(Files.writeString(path, content, UTF_8)).unit

  private def runIndex(root: FilePath, url: String = rawIndexUrl) =
    Main.program(Chunk("--index", url), root)

  private def offlineSpec = suite("Filesystem and HTTP integration")(
    test("reports each URL once, including teas added in a new category") {
      ZIO.scoped {
        for
          root        <- temporaryRoot
          requests    <- Ref.make(List.empty[String])
          html        <- Ref.make(page(List(firstTea, firstTea, "/keramika/gaiwan/", secondTea)))
          _           <- respond(rawIndexUrl, html.get.map(response), requests)
          _           <- runIndex(root)
          firstOutput <- TestConsole.output
          firstState  <- read(root.resolve(stateName))
          _           <- runIndex(root)
          unchangedOutput <- TestConsole.output
          _               <- html.set(page(List(secondTea, thirdTea)))
          _               <- runIndex(root)
          addedOutput     <- TestConsole.output
          _               <- html.set(page(Nil))
          _               <- runIndex(root)
          _               <- html.set(page(List(firstTea, thirdTea)))
          _               <- runIndex(root)
          finalOutput     <- TestConsole.output
          finalState      <- read(root.resolve(stateName))
          errors          <- TestConsole.outputErr
          calls           <- requests.get
        yield assertTrue(
          firstOutput.toList == List(s"TEA: $firstTea\n", s"TEA: $secondTea\n"),
          firstState == s"$firstTea\n$secondTea\n",
          unchangedOutput == firstOutput,
          addedOutput.toList == List(
            s"TEA: $firstTea\n",
            s"TEA: $secondTea\n",
            s"TEA: $thirdTea\n"
          ),
          finalOutput == addedOutput,
          finalState == s"$firstTea\n$secondTea\n$thirdTea\n",
          !finalState.contains("\r"),
          errors.isEmpty,
          calls == List.fill(5)(rawIndexUrl)
        )
      }
    },
    test("follows pagination and deduplicates teas across pages before remembering them") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(firstTea), Some(nextPageUrl)))),
            requests
          )
          _ <-
            respond(nextPageUrl, ZIO.succeed(response(page(List(firstTea, secondTea)))), requests)
          _      <- runIndex(root)
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
          calls  <- requests.get
        yield assertTrue(
          output.toList == List(s"TEA: $firstTea\n", s"TEA: $secondTea\n"),
          saved == s"$firstTea\n$secondTea\n",
          calls == List(rawIndexUrl, nextPageUrl)
        )
      }
    },
    test("shares cumulative URL history across index URLs in the same working directory") {
      val otherIndex = "https://store.meetea.cz/caj/"
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- respond(rawIndexUrl, ZIO.succeed(response(page(List(firstTea)))), requests)
          _ <- respond(otherIndex, ZIO.succeed(response(page(List(firstTea, secondTea)))), requests)
          _ <- runIndex(root)
          _ <- runIndex(root, otherIndex)
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
        yield assertTrue(
          output.toList == List(s"TEA: $firstTea\n", s"TEA: $secondTea\n"),
          saved == s"$firstTea\n$secondTea\n"
        )
      }
    },
    test("does not print or change history when a later page returns an HTTP failure") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve(stateName), s"$firstTea\n")
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(secondTea), Some(nextPageUrl)))),
            requests
          )
          _ <- respond(
            nextPageUrl,
            ZIO.succeed(response(page(List(thirdTea))).status(Status.ServiceUnavailable)),
            requests
          )
          err    <- runIndex(root).flip
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
        yield assertTrue(
          err == HttpError.UnexpectedStatus(
            URL.decode(nextPageUrl).toOption.get,
            Status.ServiceUnavailable
          ),
          output.isEmpty,
          saved == s"$firstTea\n"
        )
      }
    },
    test("does not print or change history when a later page has unexpected HTML") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve(stateName), s"$firstTea\n")
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(secondTea), Some(nextPageUrl)))),
            requests
          )
          _   <- respond(nextPageUrl, ZIO.succeed(response("<html>Maintenance</html>")), requests)
          err <- runIndex(root).flip
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
        yield assertTrue(
          err match
            case ParseError(message) => message.contains("missing Meetea product listing")
            case _                   => false,
          output.isEmpty,
          saved == s"$firstTea\n"
        )
      }
    },
    test("rejects pagination cycles without publishing partial results") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(firstTea), Some(nextPageUrl)))),
            requests
          )
          _ <- respond(
            nextPageUrl,
            ZIO.succeed(response(page(List(secondTea), Some(rawIndexUrl)))),
            requests
          )
          err    <- runIndex(root).flip
          output <- TestConsole.output
          calls  <- requests.get
          exists <- ZIO.attemptBlocking(Files.exists(root.resolve(stateName)))
        yield assertTrue(
          err match
            case ParseError(message) => message.contains("pagination cycle")
            case _                   => false,
          output.isEmpty,
          calls == List(rawIndexUrl, nextPageUrl),
          !exists
        )
      }
    },
    test("writes empty history and no output for a valid listing with no teas") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _ <-
            respond(rawIndexUrl, ZIO.succeed(response(page(List("/keramika/gaiwan/")))), requests)
          _      <- runIndex(root)
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
        yield assertTrue(output.isEmpty, saved.isEmpty)
      }
    },
    test("reports corrupt history with its line number without overwriting it or printing URLs") {
      val corrupt = s"$firstTea\nnot a URL\n"
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve(stateName), corrupt)
          _        <- respond(rawIndexUrl, ZIO.succeed(response(page(List(secondTea)))), requests)
          err      <- runIndex(root).flip
          output   <- TestConsole.output
          saved    <- read(root.resolve(stateName))
        yield assertTrue(
          err match
            case StateError(path, reason) =>
              path == root.resolve(stateName) && reason.contains("line 2")
            case _ => false,
          output.isEmpty,
          saved == corrupt
        )
      }
    },
    test("fails explicitly when the history path is unreadable") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- ZIO.attemptBlocking(Files.createDirectory(root.resolve(stateName)))
          _        <- respond(rawIndexUrl, ZIO.succeed(response(page(List(firstTea)))), requests)
          err      <- runIndex(root).flip
          output   <- TestConsole.output
        yield assertTrue(
          err match
            case StateError(path, reason) => path == root.resolve(stateName) && reason.nonEmpty
            case _                        => false,
          output.isEmpty
        )
      }
    },
    test("refuses a locked history, then succeeds on retry after the lock is released") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve(stateName), s"$firstTea\n")
          _ <-
            respond(rawIndexUrl, ZIO.succeed(response(page(List(firstTea, secondTea)))), requests)
          err <- ZIO.scoped {
            for
              channel <- ZIO.acquireRelease(
                ZIO.attemptBlocking(FileChannel.open(
                  root.resolve(".scraper-seen-teas.lock"),
                  StandardOpenOption.CREATE,
                  StandardOpenOption.WRITE
                ))
              )(channel => ZIO.attemptBlocking(channel.close()).orDie)
              _ <- ZIO.acquireRelease(ZIO.attemptBlocking(channel.lock()))(lock =>
                ZIO.attemptBlocking(lock.release()).orDie
              )
              err <- runIndex(root).flip
            yield err
          }
          lockedOutput <- TestConsole.output
          lockedState  <- read(root.resolve(stateName))
          _            <- runIndex(root)
          output       <- TestConsole.output
          saved        <- read(root.resolve(stateName))
        yield assertTrue(
          err match
            case StateError(_, reason) => reason.contains("another index run")
            case _                     => false,
          lockedOutput.isEmpty,
          lockedState == s"$firstTea\n",
          output.toList == List(s"TEA: $secondTea\n"),
          saved == s"$firstTea\n$secondTea\n"
        )
      }
    },
    test("reports lock-file creation failures without printing or changing history") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve(stateName), s"$firstTea\n")
          lockPath = root.resolve(".scraper-seen-teas.lock")
          _      <- ZIO.attemptBlocking(Files.createDirectory(lockPath))
          _      <- respond(rawIndexUrl, ZIO.succeed(response(page(List(secondTea)))), requests)
          err    <- runIndex(root).flip
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
        yield assertTrue(
          err match
            case StateError(path, reason) => path == lockPath && reason.nonEmpty
            case _                        => false,
          output.isEmpty,
          saved == s"$firstTea\n"
        )
      }
    }
  ).provide(TestClient.layer)

  private def liveSpec = suite("Live Meetea index")(
    test("extracts tea links from the current news listing") {
      val url = URL.decode(rawIndexUrl).toOption.get
      for
        html <- fetch(url)
        page <- parseMeeteaIndex(html, url)
      yield assertTrue(
        page.teaUrls.distinct == page.teaUrls,
        page.teaUrls.forall(url =>
          url.host.contains("store.meetea.cz") && url.queryParams.isEmpty && url.fragment.isEmpty
        )
      )
    }
  ).provide(Client.default) @@ withLiveClock @@ tag("integration")

  def spec = suite("Index mode")(offlineSpec, liveSpec)
