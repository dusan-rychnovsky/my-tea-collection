package cz.dusanrychnovsky.myteacollection.scraper.modes.batch

import cz.dusanrychnovsky.myteacollection.scraper.Main
import cz.dusanrychnovsky.myteacollection.scraper.render.*

import zio.*
import zio.http.*
import zio.json.*
import zio.json.ast.Json
import zio.test.*

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path as FilePath}
import scala.jdk.CollectionConverters.*

object BatchModeSpec extends ZIOSpecDefault:

  private def url(slug: String): String = s"https://meileaf.com/tea/$slug/"

  private def meeteaUrl(slug: String): String = s"https://store.meetea.cz/shu-puer/$slug/"

  private def page(title: String): String =
    s"""<html><body>
       |  <ol itemtype="https://schema.org/BreadcrumbList">
       |    <li><span itemprop="name">Teas</span></li>
       |    <li><span itemprop="name">White Tea</span></li>
       |    <li><span itemprop="name">$title</span></li>
       |  </ol>
       |  <h1 class="product-info__title">$title</h1>
       |  <h2 class="product-info__subtitle">Sample name</h2>
       |  <dl class="product-detail"></dl>
       |</body></html>""".stripMargin

  private def meeteaPage(title: String, imageUrls: List[String]): String =
    val main = imageUrls.headOption
      .getOrElse("/cms/img/common/missing_images/big.png")
      .replace("&", "&amp;")
    val thumbnails =
      if imageUrls.size <= 1 then ""
      else
        imageUrls.map { imageUrl =>
          s"""<a class="p-thumbnail" href="${imageUrl.replace("&", "&amp;")}">
           |  <img src="data:image/svg+xml,placeholder" data-src="/user/shop/related/small.jpg" />
           |</a>""".stripMargin
        }.mkString("\n")
    s"""<html><body>
       |  <div class="p-detail">
       |    <meta itemprop="name" content="$title" />
       |    <div class="p-image"><a class="p-main-image" href="$main"><img src="$main" /></a></div>
       |    <div class="p-thumbnails-inner">$thumbnails</div>
       |    <div class="p-short-description">
       |      <p><span>Sample name</span></p>
       |      <p><span>Sample description</span></p>
       |      <p><strong>Druh podle zpracování:</strong> Shu Puer</p>
       |    </div>
       |  </div>
       |</body></html>""".stripMargin

  private val imageBytes = Chunk[Byte](0, -1, 127, -128)

  private def imageResponse(mediaType: MediaType, bytes: Chunk[Byte]): Response =
    Response(headers = Headers(Header.ContentType(mediaType)), body = Body.fromChunk(bytes))

  private def respond(
    rawUrl: String,
    html: String,
    requests: Ref[List[String]]
  ): URIO[TestClient, Unit] =
    respond(rawUrl, Response(body = Body.fromString(html)), requests)

  private def respond(
    rawUrl: String,
    response: Response,
    requests: Ref[List[String]]
  ): URIO[TestClient, Unit] =
    TestClient.addRoute(
      RoutePattern(Method.GET, URL.decode(rawUrl).toOption.get.path) ->
        handler(requests.update(_ :+ rawUrl).as(response))
    )

  private def temporaryRoot: ZIO[Scope, Throwable, FilePath] =
    ZIO.acquireRelease(ZIO.attemptBlocking(Files.createTempDirectory("scraper batch "))) { root =>
      ZIO.attemptBlocking {
        val stream = Files.walk(root)
        val paths =
          try stream.iterator().asScala.toList
          finally stream.close()
        paths.sortBy(_.getNameCount).reverse.foreach(path => Files.delete(path))
      }.orDie
    }

  private def write(path: FilePath, content: String): Task[Unit] =
    ZIO.attemptBlocking(Files.writeString(path, content, UTF_8)).unit

  private def read(path: FilePath): Task[String] =
    ZIO.attemptBlocking(Files.readString(path, UTF_8))

  private def readBytes(path: FilePath): Task[Chunk[Byte]] =
    ZIO.attemptBlocking(Chunk.fromArray(Files.readAllBytes(path)))

  private def rootEntries(root: FilePath): Task[Set[String]] =
    ZIO.attemptBlocking {
      val stream = Files.list(root)
      try stream.iterator().asScala.map(_.getFileName.toString).toSet
      finally stream.close()
    }

  def spec = suite("Batch filesystem and HTTP integration")(
    test(
      "renders Meetea's 50 g package as a rounded per-gram price in batch JSON and single text"
    ) {
      ZIO.scoped {
        val productUrl = meeteaUrl("per-gram-price")
        val pricing =
          """<select data-parameter-name="Balení" data-parameter-id="17">
            |  <option value="71">25 g loose tea</option>
            |  <option value="32">50 g loose tea</option>
            |</select>
            |<strong class="price-final">
            |  <span class="price-final-holder 17-71">740 Kč</span>
            |  <span class="price-final-holder no-display 17-32">1 480 Kč</span>
            |</strong>""".stripMargin
        val html = meeteaPage("Priced Tea", Nil).replace(
          """<div class="p-short-description">""",
          pricing + """<div class="p-short-description">"""
        )
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve("index.txt"), s"01 Priced Tea $productUrl\n")
          _        <- respond(productUrl, html, requests)
          _        <- Main.program(Chunk("--batch", root.toString))
          json     <- read(root.resolve("01").resolve("info.json"))
          _        <- Main.program(Chunk("--format=text", productUrl))
          output   <- TestConsole.output
        yield assertTrue(
          json.fromJson[Map[String, Json]].exists(_.get("price").contains(Json.Str("29.6"))),
          output.lastOption.exists(_.linesIterator.contains("price: 29.6"))
        )
      }
    },
    test("downloads Mei Leaf's full-size gallery images into numbered files") {
      ZIO.scoped {
        val productUrl = url("gallery")
        val imageUrls = List(
          "https://meileaf.com/uploaded/first.jpg",
          "https://meileaf.com/uploaded/second.jpg?size=large"
        )
        val gallery =
          s"""<div class="product-info__gallery"><div class="image-gallery">
             |  <img class="image-gallery__main image-gallery__main--active"
             |       data-image-src="/uploaded/first.jpg" src="${imageUrls.head}" />
             |  <img class="image-gallery__main" data-image-src="/uploaded/second.jpg?size=large"
             |       src="/uploaded/resource-placeholder.jpg" />
             |  <a class="image-gallery__thumbnail-link" href="#">
             |    <img class="image-gallery__thumbnail-image" src="/uploaded/first-small.jpg" />
             |  </a>
             |</div></div>""".stripMargin
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _        <- write(root.resolve("index.txt"), s"01 Gallery Tea $productUrl\n")
          _ <- respond(
            productUrl,
            page("Gallery Tea").replace("</body>", gallery + "</body>"),
            requests
          )
          _ <- respond(
            imageUrls.head,
            imageResponse(MediaType.image.jpeg, imageBytes :+ 1.toByte),
            requests
          )
          _ <- respond(
            imageUrls(1),
            imageResponse(MediaType.image.png, imageBytes :+ 2.toByte),
            requests
          )
          _         <- Main.program(Chunk("--batch", root.toString))
          first     <- readBytes(root.resolve("01").resolve("01.jpeg"))
          second    <- readBytes(root.resolve("01").resolve("02.png"))
          filenames <- rootEntries(root.resolve("01"))
          names     <- rootEntries(root)
          requested <- requests.get
        yield assertTrue(
          first == (imageBytes :+ 1.toByte),
          second == (imageBytes :+ 2.toByte),
          filenames == Set("info.json", "01.jpeg", "02.png"),
          names == Set("index.txt", "01"),
          requested == List(productUrl) ++ imageUrls
        )
      }
    },
    test("downloads seven, one or no images with ordered names and the response's image format") {
      ZIO.scoped {
        val manyUrl = meeteaUrl("seven-images")
        val oneUrl  = meeteaUrl("one-image")
        val noneUrl = meeteaUrl("no-images")
        val imageUrls = (1 to 7).toList.map { index =>
          s"https://cdn.myshoptet.com/usr/store.meetea.cz/user/shop/big/tea-$index.jpg?x=1024&y=768"
        }
        val singleImageUrl = "https://cdn.myshoptet.com/single-image?size=large"
        val formats = List(
          MediaType.image.jpeg -> "jpeg",
          MediaType.image.png  -> "png",
          MediaType.image.webp -> "webp"
        )
        val expectedNames = imageUrls.indices.map { index =>
          f"${index + 1}%02d.${formats(index % formats.size)._2}"
        }.toSet + "info.json"
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _ <- write(
            root.resolve("index.txt"),
            s"01 Seven Images $manyUrl\n02 One Image $oneUrl\n03 No Images $noneUrl\n"
          )
          _ <- respond(manyUrl, meeteaPage("Seven Images", imageUrls), requests)
          _ <- ZIO.foreachDiscard(imageUrls.zipWithIndex) { (imageUrl, index) =>
            respond(
              imageUrl,
              imageResponse(formats(index % formats.size)._1, imageBytes :+ index.toByte),
              requests
            )
          }
          _ <- respond(oneUrl, meeteaPage("One Image", List(singleImageUrl)), requests)
          _ <- respond(singleImageUrl, imageResponse(MediaType.image.png, imageBytes), requests)
          _ <- respond(noneUrl, meeteaPage("No Images", Nil), requests)
          _ <- Main.program(Chunk("--batch", root.toString))
          manyNames <- rootEntries(root.resolve("01"))
          oneNames  <- rootEntries(root.resolve("02"))
          noneNames <- rootEntries(root.resolve("03"))
          contents <- ZIO.foreach(imageUrls.zipWithIndex) { (_, index) =>
            val filename = f"${index + 1}%02d.${formats(index % formats.size)._2}"
            readBytes(root.resolve("01").resolve(filename)).map { bytes =>
              assertTrue(bytes == (imageBytes :+ index.toByte))
            }
          }
          singleBytes <- readBytes(root.resolve("02").resolve("01.png"))
          json        <- read(root.resolve("01").resolve("info.json"))
          _           <- Main.program(Chunk("--batch", root.toString))
          requested   <- requests.get
          names       <- rootEntries(root)
        yield contents.reduce(_ && _) && assertTrue(
          manyNames == expectedNames,
          oneNames == Set("info.json", "01.png"),
          noneNames == Set("info.json"),
          singleBytes == imageBytes,
          names == Set("index.txt", "01", "02", "03"),
          requested == List(manyUrl) ++ imageUrls ++ List(oneUrl, singleImageUrl, noneUrl),
          json.fromJson[Map[String, Json]].exists(fields =>
            fields.get("title").contains(Json.Str("Seven Images")) && !fields.contains("imageUrls")
          )
        )
      }
    },
    test("single-URL mode renders only tea info without downloading gallery images") {
      val productUrl = meeteaUrl("single-mode")
      val imageUrl   = "https://cdn.myshoptet.com/single-mode.jpg"
      for
        requests  <- Ref.make(List.empty[String])
        _         <- respond(productUrl, meeteaPage("Single Mode", List(imageUrl)), requests)
        _         <- Main.program(Chunk(productUrl))
        _         <- Main.program(Chunk("--format=text", productUrl))
        requested <- requests.get
        output    <- TestConsole.output
      yield assertTrue(
        requested == List(productUrl, productUrl),
        output.size == 2,
        output.headOption.exists(_.fromJson[Map[String, Json]].exists(fields =>
          fields.get("title").contains(Json.Str("Single Mode")) && !fields.contains("imageUrls")
        )),
        output.lastOption.exists(_.startsWith("title: Single Mode\n")),
        output.forall(line => !line.contains(imageUrl))
      )
    },
    test(
      "image HTTP failures remove partial files, continue the batch and leave the tea retryable"
    ) {
      ZIO.scoped {
        val brokenUrl = meeteaUrl("image-failure")
        val goodUrl   = url("after-image-failure")
        val imageUrls =
          (1 to 3).toList.map(index => s"https://cdn.myshoptet.com/failure-$index.jpg")
        for
          root      <- temporaryRoot
          requests  <- Ref.make(List.empty[String])
          failImage <- Ref.make(true)
          _ <- write(
            root.resolve("index.txt"),
            s"01 Broken Images $brokenUrl\n02 Good Tea $goodUrl\n"
          )
          _ <- respond(brokenUrl, meeteaPage("Broken Images", imageUrls), requests)
          _ <- respond(imageUrls.head, imageResponse(MediaType.image.jpeg, imageBytes), requests)
          _ <- TestClient.addRoute(
            RoutePattern(Method.GET, URL.decode(imageUrls(1)).toOption.get.path) ->
              handler(
                requests.update(_ :+ imageUrls(1)) *>
                  failImage.get.map { failing =>
                    if failing then
                      Response(status = Status.NotFound, body = Body.fromString("missing"))
                    else imageResponse(MediaType.image.png, imageBytes)
                  }
              )
          )
          _     <- respond(imageUrls(2), imageResponse(MediaType.image.webp, imageBytes), requests)
          _     <- respond(goodUrl, page("Good Tea"), requests)
          error <- Main.program(Chunk("--batch", root.toString)).flip
          failedNames   <- rootEntries(root)
          firstRequests <- requests.get
          errors        <- TestConsole.outputErr
          goodBefore    <- read(root.resolve("02").resolve("info.json"))
          _             <- failImage.set(false)
          _             <- Main.program(Chunk("--batch", root.toString))
          retriedNames  <- rootEntries(root.resolve("01"))
          goodAfter     <- read(root.resolve("02").resolve("info.json"))
          requested     <- requests.get
        yield assertTrue(
          error == BatchError(List("01")),
          failedNames == Set("index.txt", "02"),
          firstRequests == List(brokenUrl, imageUrls.head, imageUrls(1), goodUrl),
          errors.mkString.contains(s"tea 01: image download failed at '${imageUrls(1)}': HTTP 404"),
          retriedNames == Set("info.json", "01.jpeg", "02.png", "03.webp"),
          goodAfter == goodBefore,
          requested == firstRequests ++ List(brokenUrl) ++ imageUrls
        )
      }
    },
    test(
      "rejects missing, non-image and unsupported image Content-Types without publishing folders"
    ) {
      ZIO.scoped {
        val badResponses = List(
          Response(body = Body.fromChunk(imageBytes)),
          imageResponse(MediaType.text.html, imageBytes),
          Response(
            headers = Headers(Header.Custom("Content-Type", "image/x-unknown")),
            body = Body.fromChunk(imageBytes)
          )
        )
        val goodUrl = url("after-invalid-images")
        val cases = badResponses.zipWithIndex.map { (response, index) =>
          val id = f"${index + 1}%02d"
          (
            id,
            meeteaUrl(s"invalid-image-$id"),
            s"https://cdn.myshoptet.com/invalid-$id.jpg",
            response
          )
        }
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _ <- write(
            root.resolve("index.txt"),
            cases.map { (id, productUrl, _, _) => s"$id Invalid $id $productUrl" }.mkString("\n") +
              s"\n04 Good Tea $goodUrl\n"
          )
          _ <- ZIO.foreachDiscard(cases) { (id, productUrl, imageUrl, response) =>
            respond(productUrl, meeteaPage(s"Invalid $id", List(imageUrl)), requests) *>
              respond(imageUrl, response, requests)
          }
          _         <- respond(goodUrl, page("Good Tea"), requests)
          error     <- Main.program(Chunk("--batch", root.toString)).flip
          names     <- rootEntries(root)
          errors    <- TestConsole.outputErr
          requested <- requests.get
        yield assertTrue(
          error == BatchError(List("01", "02", "03")),
          names == Set("index.txt", "04"),
          errors.mkString.contains("Content-Type: <missing>"),
          errors.mkString.contains("Content-Type: text/html"),
          errors.mkString.contains("Content-Type: image/x-unknown"),
          requested == cases.flatMap { (_, productUrl, imageUrl, _) =>
            List(productUrl, imageUrl)
          } :+ goodUrl
        )
      }
    },
    test(
      "staging cleanup attempts every file and the folder even when an image cannot be deleted"
    ) {
      ZIO.scoped {
        for
          root    <- temporaryRoot
          staging <- ZIO.attemptBlocking(Files.createDirectory(root.resolve(".scraper-cleanup")))
          locked = staging.resolve("01.jpg")
          other  = staging.resolve("02.png")
          json   = staging.resolve("info.json")
          _        <- write(locked, "locked image")
          _        <- write(other, "other image")
          _        <- write(json, "{}")
          attempts <- Ref.make(List.empty[FilePath])
          error <- removeStaging(
            staging,
            path =>
              for
                _ <- attempts.update(_ :+ path)
                _ <-
                  if path == locked then ZIO.fail(FileError(path, "simulated locked image"))
                  else
                    ZIO
                      .attemptBlocking(Files.deleteIfExists(path))
                      .mapError(error => FileError(path, error.getMessage))
                      .unit
              yield ()
          ).flip
          attempted <- attempts.get
          remaining <- rootEntries(staging)
        yield assertTrue(
          attempted.toSet == Set(locked, other, json, staging),
          remaining == Set("01.jpg"),
          error.path == staging,
          error.reason.contains("simulated locked image"),
          error.reason.contains(locked.toString)
        )
      }
    },
    test("image rendering reports write errors without replacing an existing image file") {
      ZIO.scoped {
        val rawUrl   = "https://cdn.myshoptet.com/write-failure.jpg"
        val imageUrl = URL.decode(rawUrl).toOption.get
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          path = root.resolve("01.jpeg")
          _         <- write(path, "existing image")
          _         <- respond(rawUrl, imageResponse(MediaType.image.jpeg, imageBytes), requests)
          error     <- downloadImages(List(imageUrl), root).flip
          unchanged <- read(path)
          names     <- rootEntries(root)
        yield assertTrue(
          error.url == imageUrl,
          error.reason.contains(s"cannot write '$path'"),
          unchanged == "existing image",
          names == Set("01.jpeg")
        )
      }
    },
    test(
      "scrapes every missing ID in index order, writes JSON, and leaves existing folders untouched"
    ) {
      ZIO.scoped {
        val firstUrl    = url("first")
        val secondUrl   = url("second")
        val secondTitle = "B\u00EDl\u00E1 Tea"
        for
          root <- temporaryRoot
          _    <- ZIO.attemptBlocking(Files.createDirectory(root.resolve("1")))
          _    <- write(root.resolve("1").resolve("info.json"), "existing data")
          _    <- ZIO.attemptBlocking(Files.createDirectory(root.resolve("03")))
          index =
            s"01 Existing tea https://example.com/first\n02 Indexed first $firstUrl\n\n03 Another existing tea https://example.com/third\n04 $secondTitle $secondUrl\n"
          _              <- write(root.resolve("index.txt"), index)
          requests       <- Ref.make(List.empty[String])
          _              <- respond(firstUrl, page("First Tea"), requests)
          _              <- respond(secondUrl, page(secondTitle), requests)
          _              <- Main.program(Chunk("--batch", root.toString))
          first          <- read(root.resolve("02").resolve("info.json"))
          second         <- read(root.resolve("04").resolve("info.json"))
          existing       <- read(root.resolve("1").resolve("info.json"))
          names          <- rootEntries(root)
          output         <- TestConsole.output
          warnings       <- TestConsole.outputErr
          _              <- Main.program(Chunk(s"--batch=$root"))
          requested      <- requests.get
          allOutput      <- TestConsole.output
          untouchedIndex <- read(root.resolve("index.txt"))
        yield assertTrue(
          requested == List(firstUrl, secondUrl),
          names == Set("index.txt", "1", "02", "03", "04"),
          existing == "existing data",
          untouchedIndex == index,
          first.fromJson[Map[String, Json]].exists(fields =>
            fields.get("title").contains(Json.Str("First Tea")) &&
              fields.get("url").contains(Json.Str(firstUrl)) &&
              fields.get("types").contains(Json.Arr(Json.Str("White Tea"))) &&
              fields.get("inStock").contains(Json.Bool(true)) &&
              fields.get("tags").contains(Json.Arr()) &&
              fields.get("elevation").contains(Json.Str("N/A"))
          ),
          second.fromJson[Map[String, Json]].exists(_.get("title").contains(Json.Str(secondTitle))),
          first.endsWith("\n") && !first.contains("\r"),
          second.endsWith("\n") && !second.contains("\r"),
          output.last == "Batch finished: 2 scraped, 2 skipped, 0 failed.\n",
          allOutput.last == "Batch finished: 0 scraped, 4 skipped, 0 failed.\n",
          warnings.size == 1,
          warnings.mkString.contains("Indexed first"),
          warnings.mkString.contains("First Tea")
        )
      }
    },
    test(
      "continues after vendor, parsing and write failures, and failed teas can be retried"
    ) {
      ZIO.scoped {
        val brokenUrl         = url("broken")
        val firstGoodUrl      = url("good-one")
        val collisionUrl      = meeteaUrl("collision")
        val collisionImageUrl = "https://cdn.myshoptet.com/collision.jpg"
        val lastGoodUrl       = url("good-two")
        val failedIds         = List("01", "03", "06")
        for
          root <- temporaryRoot
          _ <- write(
            root.resolve("index.txt"),
            s"01 Broken $brokenUrl\n02 Good One $firstGoodUrl\n03 Unknown https://example.com/tea\n06 Collision $collisionUrl\n07 Good Two $lastGoodUrl\n"
          )
          _        <- write(root.resolve("06"), "do not replace")
          requests <- Ref.make(List.empty[String])
          _        <- respond(brokenUrl, "<html></html>", requests)
          _        <- respond(firstGoodUrl, page("Good One"), requests)
          _ <- respond(collisionUrl, meeteaPage("Collision", List(collisionImageUrl)), requests)
          _ <- respond(collisionImageUrl, imageResponse(MediaType.image.jpeg, imageBytes), requests)
          _ <- respond(lastGoodUrl, page("Good Two"), requests)
          err       <- Main.program(Chunk("--batch", root.toString)).flip
          names     <- rootEntries(root)
          first     <- read(root.resolve("02").resolve("info.json"))
          last      <- read(root.resolve("07").resolve("info.json"))
          collision <- read(root.resolve("06"))
          requested <- requests.get
          errors    <- TestConsole.outputErr
          output    <- TestConsole.output
          _         <- ZIO.attemptBlocking(Files.delete(root.resolve("06")))
          retryIndex = failedIds.map(id => s"$id Retry $id ${url(s"retry-$id")}").mkString("\n")
          _ <- write(
            root.resolve("index.txt"),
            s"$retryIndex\n02 Existing $firstGoodUrl\n07 Existing $lastGoodUrl\n"
          )
          _ <- ZIO.foreachDiscard(failedIds) { id =>
            respond(url(s"retry-$id"), page(s"Retry $id"), requests)
          }
          _            <- Main.program(Chunk("--batch", root.toString))
          retriedNames <- rootEntries(root)
          firstAfter   <- read(root.resolve("02").resolve("info.json"))
          lastAfter    <- read(root.resolve("07").resolve("info.json"))
        yield assertTrue(
          err == BatchError(failedIds),
          names == Set("index.txt", "02", "06", "07"),
          collision == "do not replace",
          requested == List(brokenUrl, firstGoodUrl, collisionUrl, collisionImageUrl, lastGoodUrl),
          failedIds.forall(id => errors.mkString.contains(s"tea $id:")),
          errors.mkString.contains("product-info__title"),
          errors.mkString.contains("no vendor registered for host: example.com"),
          errors.mkString.contains("file failure"),
          output.last == "Batch finished: 2 scraped, 0 skipped, 3 failed.\n",
          retriedNames == Set("index.txt", "01", "02", "03", "06", "07"),
          firstAfter == first,
          lastAfter == last
        )
      }
    },
    test("rejects malformed or duplicate numerical IDs before scraping or creating folders") {
      ZIO.scoped {
        val cases = List(
          (s"\nnot-an-id Tea ${url("first")}\n", 2, "positive numerical id"),
          (s"00 Tea ${url("first")}\n", 1, "positive numerical id"),
          ("171\n", 1, "positive numerical id"),
          (s"01 First ${url("first")}\n1 Duplicate ${url("second")}\n", 2, "duplicate tea id")
        )
        for
          root <- temporaryRoot
          results <- ZIO.foreach(cases) { (content, expectedLine, reason) =>
            for
              _     <- write(root.resolve("index.txt"), content)
              err   <- Main.program(Chunk("--batch", root.toString)).flip
              names <- rootEntries(root)
            yield assertTrue(
              err match
                case IndexError(path, line, diagnostic) =>
                  path == root.resolve("index.txt") && line == expectedLine && diagnostic.contains(
                    reason
                  )
                case _ => false,
              names == Set("index.txt")
            )
          }
          output <- TestConsole.output
        yield results.reduce(_ && _) && assertTrue(output.isEmpty)
      }
    },
    test("canonicalizes HTTP(S) schemes without changing path or query casing") {
      ZIO.scoped {
        val cases = List(
          "HTTP"  -> "http",
          "HtTp"  -> "http",
          "HTTPS" -> "https",
          "hTtPs" -> "https"
        ).zipWithIndex.map { case ((inputScheme, expectedScheme), offset) =>
          val id   = f"${offset + 1}%02d"
          val host = if offset == 3 then "meileaf.com:8443" else "meileaf.com"
          val rest = s"$host/tea/Case-Sensitive-$id/?Token=AbC$id"
          (id, s"$inputScheme://$rest", s"$expectedScheme://$rest")
        }
        for
          root     <- temporaryRoot
          requests <- Ref.make(List.empty[String])
          _ <- ZIO.foreachDiscard(cases) { case (id, _, expectedUrl) =>
            respond(expectedUrl, page(s"Tea $id"), requests)
          }
          index = cases.map { case (id, rawUrl, _) => s"$id Tea $id $rawUrl" }.mkString("\n") + "\n"
          _ <- write(root.resolve("index.txt"), index)
          _ <- Main.program(Chunk("--batch", root.toString))
          results <- ZIO.foreach(cases) { case (id, _, expectedUrl) =>
            read(root.resolve(id).resolve("info.json")).map { json =>
              assertTrue(
                json.fromJson[Map[String, Json]].exists(
                  _.get("url").contains(Json.Str(expectedUrl))
                )
              )
            }
          }
          requested <- requests.get
        yield results.reduce(_ && _) && assertTrue(requested == cases.map(_._3))
      }
    },
    test("validates mandatory fields and URLs even for existing IDs before scraping") {
      ZIO.scoped {
        val goodUrl = url("existing-validation-good")
        val invalidRows = List(
          "02 Existing",
          s"02 ${url("missing-title")}",
          "02 Existing tea without-url",
          "02 Invalid https://[",
          "02 Invalid https:///tea",
          "02 Invalid ftp://example.com/tea"
        )
        for
          root     <- temporaryRoot
          _        <- ZIO.attemptBlocking(Files.createDirectory(root.resolve("2")))
          requests <- Ref.make(List.empty[String])
          _        <- respond(goodUrl, page("Good"), requests)
          results <- ZIO.foreach(invalidRows) { row =>
            for
              _     <- write(root.resolve("index.txt"), s"01 Good $goodUrl\n$row\n")
              err   <- Main.program(Chunk("--batch", root.toString)).flip
              names <- rootEntries(root)
            yield assertTrue(
              err match
                case IndexError(path, line, reason) =>
                  path == root.resolve("index.txt") && line == 2 && reason.nonEmpty
                case _ => false,
              names == Set("index.txt", "2")
            )
          }
          requested <- requests.get
          output    <- TestConsole.output
          errors    <- TestConsole.outputErr
        yield results.reduce(_ && _) && assertTrue(
          requested.isEmpty,
          output.isEmpty,
          errors.isEmpty
        )
      }
    },
    test("rejects a malformed pending URL before scraping earlier valid records") {
      ZIO.scoped {
        val goodUrl = url("pending-validation-good")
        for
          root      <- temporaryRoot
          requests  <- Ref.make(List.empty[String])
          _         <- respond(goodUrl, page("Good"), requests)
          _         <- write(root.resolve("index.txt"), s"01 Good $goodUrl\n02 Bad https://[\n")
          err       <- Main.program(Chunk("--batch", root.toString)).flip
          requested <- requests.get
          names     <- rootEntries(root)
          output    <- TestConsole.output
        yield assertTrue(
          err match
            case IndexError(path, line, reason) =>
              path == root.resolve("index.txt") && line == 2 && reason.contains("invalid URL")
            case _ => false,
          requested.isEmpty,
          names == Set("index.txt"),
          output.isEmpty
        )
      }
    },
    test("cleanup failures preserve publication errors and do not abort the batch") {
      ZIO.scoped {
        val collisionUrl = url("cleanup-collision")
        val goodUrl      = url("cleanup-good")
        for
          root <- temporaryRoot
          _ <- write(
            root.resolve("index.txt"),
            s"01 Collision $collisionUrl\n02 Good $goodUrl\n"
          )
          _               <- write(root.resolve("01"), "existing file")
          requests        <- Ref.make(List.empty[String])
          _               <- respond(collisionUrl, page("Collision"), requests)
          _               <- respond(goodUrl, page("Good"), requests)
          cleanupAttempts <- Ref.make(List.empty[FilePath])
          err <- scrapeBatch(
            root,
            staging =>
              cleanupAttempts.update(_ :+ staging) *>
                ZIO.fail(FileError(staging, "simulated cleanup failure"))
          ).flip
          staging   <- cleanupAttempts.get
          unchanged <- read(root.resolve("01"))
          good      <- read(root.resolve("02").resolve("info.json"))
          requested <- requests.get
          output    <- TestConsole.output
          errors    <- TestConsole.outputErr
          _         <- ZIO.attemptBlocking(Files.delete(root.resolve("01")))
          _         <- Main.program(Chunk("--batch", root.toString))
          retried   <- read(root.resolve("01").resolve("info.json"))
          goodAfter <- read(root.resolve("02").resolve("info.json"))
        yield assertTrue(
          err == BatchError(List("01")),
          unchanged == "existing file",
          requested == List(collisionUrl, goodUrl),
          staging.size == 1,
          errors.size == 2,
          errors.mkString.contains("staging cleanup failed"),
          errors.mkString.contains("simulated cleanup failure"),
          errors.mkString.contains(s"tea 01: file failure at '${root.resolve("01")}'"),
          output.last == "Batch finished: 1 scraped, 0 skipped, 1 failed.\n",
          retried.fromJson[Map[String, Json]].exists(
            _.get("title").contains(Json.Str("Collision"))
          ),
          goodAfter == good
        )
      }
    },
    test("reports a missing index as a typed file error") {
      ZIO.scoped {
        for
          root  <- temporaryRoot
          err   <- Main.program(Chunk("--batch", root.toString)).flip
          names <- rootEntries(root)
        yield assertTrue(
          err match
            case FileError(path, reason) => path == root.resolve("index.txt") && reason.nonEmpty
            case _                       => false,
          names.isEmpty
        )
      }
    },
    test("the app reports all failed teas and the final batch failure to stderr") {
      ZIO.scoped {
        val expected = BatchError(List("01", "02"))
        for
          root <- temporaryRoot
          _ <- write(
            root.resolve("index.txt"),
            "01 Unsupported https://example.com/tea\n02 Unsupported too https://example.net/tea\n"
          )
          err <- Main.run
            .provide(
              ZLayer.succeed(ZIOAppArgs(Chunk("--batch", root.toString))),
              Scope.default
            )
            .flip
          output <- TestConsole.output
          errors <- TestConsole.outputErr
        yield assertTrue(
          err == expected,
          output.last == "Batch finished: 0 scraped, 0 skipped, 2 failed.\n",
          errors.mkString.contains("tea 01:"),
          errors.mkString.contains("tea 02:"),
          errors.mkString.endsWith(s"${expected.message}\n")
        )
      }
    }
  ).provide(TestClient.layer)
