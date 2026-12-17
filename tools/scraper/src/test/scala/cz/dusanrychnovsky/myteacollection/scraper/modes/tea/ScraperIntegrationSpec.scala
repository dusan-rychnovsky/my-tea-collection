package cz.dusanrychnovsky.myteacollection.scraper.modes.tea

import cz.dusanrychnovsky.myteacollection.scraper.domain.*
import cz.dusanrychnovsky.myteacollection.scraper.Main
import cz.dusanrychnovsky.myteacollection.scraper.parse.*

import zio.*
import zio.http.*
import zio.json.*
import zio.json.ast.Json
import zio.test.*
import zio.test.TestAspect.*

object ScraperIntegrationSpec extends ZIOSpecDefault:

  private val fixtureUrl =
    URL.decode("https://store.meetea.cz/shu-puer/esence-2014/").toOption.get

  private val fixtureImageUrl =
    "https://cdn.myshoptet.com/usr/store.meetea.cz/user/shop/big/esence-2014.jpg"

  private val fixtureHtml =
    s"""<html><body>
       |  <div class="p-detail">
       |    <meta itemprop="name" content="Esence 2014" />
       |    <div class="p-image">
       |      <a class="p-main-image" href="$fixtureImageUrl"><img src="$fixtureImageUrl" /></a>
       |    </div>
       |    <div class="p-short-description">
       |      <p><span>2014 Haiwan Laochatou 9908 Fangcha</span></p>
       |      <p><span>Likérový, hřejivý shu puer s hustě sladkou chutí a vůní připomínající vanilkový pudink, višně a třtinový cukr, s dlouhou sametovou dochutí.</span></p>
       |      <hr />
       |      <p><strong>Původ:</strong> Menghai, provincie Yunnan, Čína<br />
       |        <strong>Odrůda:</strong> Dayezhong - Velkolistý čajovník, staré stromy<br />
       |        <strong>Doba sklizně:</strong> 2014<br />
       |        <strong>Druh podle zpracování:</strong> Tmavý čaj (Shu Puer)</p>
       |    </div>
       |  </div>
       |</body></html>""".stripMargin

  private val liveMeeteaUrl = "https://store.meetea.cz/sheng-puer/8582-menghai-tf-1998/"

  private def serveFixture(html: String): URIO[TestClient, Unit] =
    TestClient.addRoute(
      RoutePattern(Method.GET, fixtureUrl.path) ->
        handler(Response(body = Body.fromString(html)))
    )

  private def scrapeUrl(raw: String)
    : ZIO[Client, HttpError | ParseError | UnsupportedVendorError, TeaListing] =
    for
      url     <- ZIO.fromEither(URL.decode(raw)).orDie
      listing <- scrapeTea(url)
    yield listing

  private def fixtureSpec = suite("Fixed HTML over HTTP")(
    test("prints JSON when explicitly selected for a tea with missing metadata") {
      for
        _      <- serveFixture(fixtureHtml)
        _      <- Main.program(Chunk("--format=json", fixtureUrl.encode))
        output <- TestConsole.output
      yield assertTrue(
        output.size == 1,
        output.mkString.fromJson[Map[String, Json]].exists(fields =>
          fields.get("title").contains(Json.Str("Esence 2014")) &&
            fields.get("elevation").contains(Json.Str("N/A")) &&
            fields.get("price").contains(Json.Str("N/A"))
        )
      )
    },
    test("parses complete Meetea metadata and a single image without thumbnails") {
      for
        _       <- serveFixture(fixtureHtml)
        listing <- scrapeTea(fixtureUrl)
      yield assertTrue(
        listing.info == TeaInfo(
          title = Title("Esence 2014"),
          name = Name("2014 Haiwan Laochatou 9908 Fangcha"),
          description = Description(
            "Likérový, hřejivý shu puer s hustě sladkou chutí a vůní připomínající vanilkový pudink, višně a třtinový cukr, s dlouhou sametovou dochutí."
          ),
          types = Set(TeaType.ShuPuerh),
          vendor = Vendor.Meetea,
          url = fixtureUrl,
          season = Some(Season.Year(2014)),
          cultivar = Some("Dayezhong - Velkolistý čajovník, staré stromy"),
          origin = Some(Location("Čína", "provincie Yunnan", "Menghai")),
          elevation = None,
          brewingInstructions = "N/A",
          inStock = true
        ),
        listing.imageUrls.map(_.encode) == List(fixtureImageUrl)
      )
    },
    test("recognizes ripened tea in fetched vendor HTML as Shu Puerh") {
      val html = fixtureHtml.replace("Shu Puer", "Ripened Tea")
      for
        _       <- serveFixture(html)
        listing <- scrapeTea(fixtureUrl)
      yield assertTrue(listing.info.types == Set(TeaType.ShuPuerh))
    },
    test("returns no images when the product declares only a missing-images placeholder") {
      val html = fixtureHtml.replace(fixtureImageUrl, "/cms/img/common/missing_images/big.png")
      for
        _       <- serveFixture(html)
        listing <- scrapeTea(fixtureUrl)
      yield assertTrue(
        listing.info.title == Title("Esence 2014"),
        listing.imageUrls.isEmpty
      )
    }
  ).provide(TestClient.layer)

  private def liveSpec = suite("Live vendor pages")(
    test("parses Jade Star 9 from meileaf.com") {
      val raw      = "https://meileaf.com/tea/tea-jtic/"
      val expected = URL.decode(raw).toOption.get
      scrapeUrl(raw).map { listing =>
        assertTrue(
          listing.info == TeaInfo(
            title = Title("Jade Star 9"),
            name = Name("2008 Bai Mu Dan and Shou Mei"),
            description = Description("N/A"),
            types = Set(TeaType.WhiteTea),
            vendor = Vendor.MeiLeaf,
            url = expected,
            season = Some(Season.SeasonOfYear(SeasonName.Spring, 2008)),
            cultivar = Some("Da Bai"),
            origin = Some(Location("China", "Fujian", "Fuding")),
            elevation = Some(Elevation(900)),
            brewingInstructions = "N/A",
            inStock = true
          ),
          listing.imageUrls.map(_.encode) == List(
            "/uploaded/thumbnails/69b2f4f740ece264233282_36075477da4b2cbf_8f15c9b3.jpg",
            "/uploaded/thumbnails/69b2f4f746816250117074_36075477da4b2cbf_8f15c9b3.jpg",
            "/uploaded/thumbnails/69b2f4f76317d964042660_36075477da4b2cbf_8f15c9b3.jpg",
            "/uploaded/thumbnails/69b2f4f5d1df4272848527_36075477da4b2cbf_129c122e.jpg"
          ).map(path => s"https://meileaf.com$path")
        )
      }
    },
    test("extracts seven full-size gallery images from Find Your Sunshine 2") {
      val expectedPaths = List(
        "/uploaded/thumbnails/6290fa144e8918.56415674_36075477da4b2cbf_ef60ec68.jpg",
        "/uploaded/thumbnails/6290fa159e8838.67023599_36075477da4b2cbf_986881ed.jpg",
        "/uploaded/thumbnails/6290fa15b267d6.50116530_36075477da4b2cbf_986881ed.jpg",
        "/uploaded/thumbnails/6290fa15668893.95363527_36075477da4b2cbf_986881ed.jpg",
        "/uploaded/thumbnails/64055e53ea8826.95901749_36075477da4b2cbf_8b747642.jpg",
        "/uploaded/thumbnails/640aa310d618d6.45598105_36075477da4b2cbf_0282cb97.jpg",
        "/uploaded/thumbnails/65aaa3e53718d8.82903459_36075477da4b2cbf_7f96b142.jpg"
      )
      scrapeUrl("https://meileaf.com/tea/find-your-sunshine-2/").map { listing =>
        assertTrue(
          listing.info.title == Title("Find Your Sunshine 2"),
          listing.imageUrls.map(_.encode) == expectedPaths.map(path => s"https://meileaf.com$path")
        )
      }
    },
    test("prints a complete JSON document by default") {
      for
        _      <- Main.program(Chunk("https://meileaf.com/tea/tea-jtic/"))
        output <- TestConsole.output
      yield assertTrue(
        output.size == 1,
        output.mkString.fromJson[Map[String, Json]].exists(fields =>
          fields.get("title").contains(Json.Str("Jade Star 9")) &&
            fields.get("types").contains(Json.Arr(Json.Str("White Tea"))) &&
            fields.get("inStock").contains(Json.Bool(true))
        )
      )
    },
    test("prints JSON when explicitly selected for a live Meetea product") {
      for
        _      <- Main.program(Chunk("--format=json", liveMeeteaUrl))
        output <- TestConsole.output
      yield assertTrue(
        output.size == 1,
        output.mkString.fromJson[Map[String, Json]].exists(fields =>
          fields.get("title").contains(Json.Str("8582 Menghai TF 1998")) &&
            fields.get("elevation").contains(Json.Str("N/A"))
        )
      )
    },
    test("preserves plain text output when selected") {
      for
        _      <- Main.program(Chunk("--format", "text", "https://meileaf.com/tea/tea-jtic/"))
        output <- TestConsole.output
      yield assertTrue(
        output.size == 1,
        output.mkString.startsWith("title: Jade Star 9\n"),
        output.mkString.contains("types: White Tea\n"),
        output.mkString.contains("origin: Fuding, Fujian, China\n"),
        output.mkString.endsWith("inStock: true\n")
      )
    },
    test("parses 8582 Menghai TF 1998 with descriptive metadata and full-size images") {
      val expected = URL.decode(liveMeeteaUrl).toOption.get
      scrapeUrl(liveMeeteaUrl).map { listing =>
        assertTrue(
          listing.info.title == Title("8582 Menghai TF 1998"),
          listing.info.name.value.nonEmpty,
          listing.info.description.value.nonEmpty,
          listing.info.types == Set(TeaType.ShengPuerh),
          listing.info.vendor == Vendor.Meetea,
          listing.info.url == expected,
          listing.info.season.contains(Season.Year(1998)),
          listing.info.cultivar.nonEmpty,
          listing.info.origin.nonEmpty,
          listing.imageUrls.nonEmpty,
          listing.imageUrls.distinct == listing.imageUrls,
          listing.imageUrls.forall(url =>
            url.host.contains("cdn.myshoptet.com") && url.path.encode.contains("/shop/big/")
          )
        )
      }
    }
  ).provide(Client.default) @@ withLiveClock @@ tag("integration")

  def spec = suite("Scraper integration")(fixtureSpec, liveSpec)
