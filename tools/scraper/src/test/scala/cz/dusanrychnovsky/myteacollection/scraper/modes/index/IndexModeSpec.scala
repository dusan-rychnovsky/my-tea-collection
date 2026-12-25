package cz.dusanrychnovsky.myteacollection.scraper.modes.index

import cz.dusanrychnovsky.myteacollection.scraper.Main
import cz.dusanrychnovsky.myteacollection.scraper.domain.{TeaIndexEntry, Title}
import cz.dusanrychnovsky.myteacollection.scraper.notifications.*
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
  private val titles = Map(
    firstTea  -> "First tea",
    secondTea -> "Second tea",
    thirdTea  -> "Third tea"
  )

  private def page(urls: List[String], next: Option[String] = None): String =
    val cards = urls.map { url =>
      s"""<div class="product" data-micro="product"><a class="name" href="$url">${titles.getOrElse(
          url,
          "Tea"
        )}</a></div>"""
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

  private def runNotifyingIndex(
    root: FilePath,
    send: (GmailConfig, TeaIndexEntry) => IO[MailError, Unit]
  ) =
    runIndexMode(
      URL.decode(rawIndexUrl).toOption.get,
      root,
      true,
      send
    )

  private def offlineSpec = suite("Filesystem and HTTP integration")(
    test("discovery returns only new URLs without processing or changing history") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve(stateName), s"$firstTea\n")
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(firstTea, secondTea, secondTea)))),
            requests
          )
          fresh <- scrapeIndex(
            URL.decode(rawIndexUrl).toOption.get,
            Set(URL.decode(firstTea).toOption.get)
          )
          saved  <- read(root.resolve(stateName))
          output <- TestConsole.output
        yield assertTrue(
          fresh == List(TeaIndexEntry(Title("Second tea"), URL.decode(secondTea).toOption.get)),
          saved == s"$firstTea\n",
          output.isEmpty
        )
      }
    },
    test("prints and checkpoints without calling the sender when notifications are disabled") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          attempts <- Ref.make(List.empty[String])
          _ <-
            respond(rawIndexUrl, ZIO.succeed(response(page(List(firstTea, secondTea)))), requests)
          _ <- runIndexMode(
            URL.decode(rawIndexUrl).toOption.get,
            root,
            false,
            (_, tea) => attempts.update(_ :+ tea.url.encode)
          ).provideSome[Client](Runtime.setConfigProvider(ConfigProvider.fromMap(Map.empty[
            String,
            String
          ])))
          calls  <- attempts.get
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
        yield assertTrue(
          calls.isEmpty,
          output.toList == List(s"First tea $firstTea\n", s"Second tea $secondTea\n"),
          saved == s"$firstTea\n$secondTea\n"
        )
      }
    },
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
          firstOutput.toList == List(s"First tea $firstTea\n", s"Second tea $secondTea\n"),
          firstState == s"$firstTea\n$secondTea\n",
          unchangedOutput == firstOutput,
          addedOutput.toList == List(
            s"First tea $firstTea\n",
            s"Second tea $secondTea\n",
            s"Third tea $thirdTea\n"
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
          _ <- respond(
            nextPageUrl,
            ZIO.succeed(response(page(List(firstTea, secondTea)).replace(
              "First tea",
              "Changed title"
            ))),
            requests
          )
          _      <- runIndex(root)
          output <- TestConsole.output
          saved  <- read(root.resolve(stateName))
          calls  <- requests.get
        yield assertTrue(
          output.toList == List(s"First tea $firstTea\n", s"Second tea $secondTea\n"),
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
          output.toList == List(s"First tea $firstTea\n", s"Second tea $secondTea\n"),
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
          output.toList == List(s"Second tea $secondTea\n"),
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

  private def notificationSpec = suite("Blocking notifications")(
    test("sends each email before printing and checkpointing that tea") {
      ZIO.scoped {
        for
          root      <- temporaryRoot
          requests  <- Ref.make(List.empty[String])
          snapshots <- Ref.make(List.empty[(String, String, List[String], String)])
          _         <- write(root.resolve(stateName), s"$firstTea\n")
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(firstTea, secondTea, thirdTea)))),
            requests
          )
          _ <- runNotifyingIndex(
            root,
            (_, tea) =>
              for
                output <- TestConsole.output
                saved  <- read(root.resolve(stateName)).orDie
                _ <- snapshots.update(_ :+ (tea.title.value, tea.url.encode, output.toList, saved))
              yield ()
          )
          beforeSend <- snapshots.get
          output     <- TestConsole.output
          saved      <- read(root.resolve(stateName))
        yield assertTrue(
          beforeSend == List(
            ("Second tea", secondTea, Nil, s"$firstTea\n"),
            ("Third tea", thirdTea, List(s"Second tea $secondTea\n"), s"$firstTea\n$secondTea\n")
          ),
          output.toList == List(s"Second tea $secondTea\n", s"Third tea $thirdTea\n"),
          saved == s"$firstTea\n$secondTea\n$thirdTea\n"
        )
      }
    },
    test("a sender defect does not checkpoint the current tea or process later teas") {
      ZIO.scoped {
        val failure = new java.io.IOException("simulated sender failure")
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          attempts <- Ref.make(List.empty[String])
          _ <-
            respond(rawIndexUrl, ZIO.succeed(response(page(List(firstTea, secondTea)))), requests)
          result <- runNotifyingIndex(
            root,
            (_, tea) => attempts.update(_ :+ tea.url.encode) *> ZIO.die(failure)
          ).exit
          calls  <- attempts.get
          output <- TestConsole.output
          exists <- ZIO.attemptBlocking(Files.exists(root.resolve(stateName)))
        yield assertTrue(
          result match
            case Exit.Failure(cause) => cause.dieOption.contains(failure)
            case _                   => false,
          calls == List(firstTea),
          output.isEmpty,
          !exists
        )
      }
    },
    test("checkpoints only after all recipients succeed and retries a partially delivered tea") {
      ZIO.scoped {
        val failedUrl = URL.decode(secondTea).toOption.get
        val failure   = MailError(failedUrl, "simulated SMTP failure")
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          attempts <- Ref.make(List.empty[(String, String)])
          fail     <- Ref.make(true)
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(firstTea, secondTea, thirdTea)))),
            requests
          )
          send = (config: GmailConfig, tea: TeaIndexEntry) =>
            ZIO.foreachDiscard(config.recipients) { recipient =>
              attempts.update(_ :+ (tea.url.encode, recipient)) *>
                fail.get.flatMap(shouldFail =>
                  if shouldFail && tea.url == failedUrl && recipient == "friend@example.com" then
                    ZIO.fail(failure)
                  else ZIO.unit
                )
            }
          error          <- runNotifyingIndex(root, send).flip
          failedState    <- read(root.resolve(stateName))
          failedAttempts <- attempts.get
          failedOutput   <- TestConsole.output
          _              <- fail.set(false)
          _              <- runNotifyingIndex(root, send)
          retriedOutput  <- TestConsole.output
          _              <- runNotifyingIndex(root, send)
          repeatedOutput <- TestConsole.output
          finalState     <- read(root.resolve(stateName))
          finalAttempts  <- attempts.get
        yield assertTrue(
          error == failure,
          failedState == s"$firstTea\n",
          failedAttempts == List(
            (firstTea, "recipient@example.com"),
            (firstTea, "friend@example.com"),
            (secondTea, "recipient@example.com"),
            (secondTea, "friend@example.com")
          ),
          failedOutput.toList == List(s"First tea $firstTea\n"),
          retriedOutput.toList == List(
            s"First tea $firstTea\n",
            s"Second tea $secondTea\n",
            s"Third tea $thirdTea\n"
          ),
          repeatedOutput == retriedOutput,
          finalState == s"$firstTea\n$secondTea\n$thirdTea\n",
          finalAttempts == List(firstTea, secondTea, secondTea, thirdTea)
            .flatMap(tea => List((tea, "recipient@example.com"), (tea, "friend@example.com")))
        )
      }
    },
    test("does not send notifications when a later index page fails") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          attempts <- Ref.make(List.empty[String])
          _ <- respond(
            rawIndexUrl,
            ZIO.succeed(response(page(List(firstTea), Some(nextPageUrl)))),
            requests
          )
          _ <- respond(
            nextPageUrl,
            ZIO.succeed(response(page(List(secondTea))).status(Status.ServiceUnavailable)),
            requests
          )
          error <- runNotifyingIndex(
            root,
            (_, tea) => attempts.update(_ :+ tea.url.encode)
          ).flip
          calls  <- attempts.get
          exists <- ZIO.attemptBlocking(Files.exists(root.resolve(stateName)))
        yield assertTrue(
          error == HttpError.UnexpectedStatus(
            URL.decode(nextPageUrl).toOption.get,
            Status.ServiceUnavailable
          ),
          calls.isEmpty,
          !exists
        )
      }
    },
    test("aborts later emails if history cannot be saved after a successful send") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          attempts <- Ref.make(List.empty[String])
          _ <-
            respond(rawIndexUrl, ZIO.succeed(response(page(List(firstTea, secondTea)))), requests)
          error <- runNotifyingIndex(
            root,
            (_, tea) =>
              attempts.update(_ :+ tea.url.encode) *>
                ZIO.attemptBlocking(Files.createDirectory(root.resolve(stateName))).orDie.unit
          ).flip
          calls  <- attempts.get
          output <- TestConsole.output
        yield assertTrue(
          error match
            case StateError(path, reason) => path == root.resolve(stateName) && reason.nonEmpty
            case _                        => false,
          calls == List(firstTea),
          output.toList == List(s"First tea $firstTea\n")
        )
      }
    },
    test("a failed first email leaves history unchanged and aborts later notifications") {
      ZIO.scoped {
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          attempts <- Ref.make(List.empty[String])
          _ <-
            respond(rawIndexUrl, ZIO.succeed(response(page(List(firstTea, secondTea)))), requests)
          error <- runNotifyingIndex(
            root,
            (_, tea) =>
              attempts.update(_ :+ tea.url.encode) *> ZIO.fail(MailError(tea.url, "send failed"))
          ).flip
          calls  <- attempts.get
          output <- TestConsole.output
          exists <- ZIO.attemptBlocking(Files.exists(root.resolve(stateName)))
        yield assertTrue(
          error == MailError(URL.decode(firstTea).toOption.get, "send failed"),
          calls == List(firstTea),
          output.isEmpty,
          !exists
        )
      }
    }
  ).provide(
    TestClient.layer,
    Runtime.setConfigProvider(ConfigProvider.fromMap(Map(
      "TEA_GMAIL_ADDRESS"      -> "sender@example.com",
      "TEA_GMAIL_APP_PASSWORD" -> "abcdefghijklmnop",
      "TEA_NOTIFY_TO"          -> "recipient@example.com,friend@example.com"
    )))
  )

  private def liveSpec = suite("Live Meetea index")(
    test("extracts tea links from the current news listing") {
      val url = URL.decode(rawIndexUrl).toOption.get
      for
        html <- fetch(url)
        page <- parseMeeteaIndex(html, url)
      yield assertTrue(
        page.teas.distinctBy(_.url) == page.teas,
        page.teas.forall(tea =>
          tea.title.value.nonEmpty && tea.url.host.contains("store.meetea.cz") &&
            tea.url.queryParams.isEmpty && tea.url.fragment.isEmpty
        )
      )
    }
  ).provide(Client.default) @@ withLiveClock @@ tag("integration")

  def spec = suite("Index mode")(offlineSpec, notificationSpec, liveSpec)
