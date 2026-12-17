package cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meetea

import cz.dusanrychnovsky.myteacollection.scraper.domain.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.*

import org.jsoup.Jsoup
import zio.*
import zio.http.URL
import zio.test.*

object TeaParserSpec extends ZIOSpecDefault:

  private val sampleUrl: URL =
    URL.decode("https://store.meetea.cz/zeleny-caj/heritage-green-2026/").toOption.get

  private val sampleHtml =
    """
      |<html>
      |  <body>
      |    <div class="p-detail" itemscope itemtype="https://schema.org/Product">
      |      <meta itemprop="name" content="Heritage Green 2026" />
      |      <div class="p-detail-inner">
      |        <h1>  Heritage Green 2026</h1>
      |        <div class="p-short-description">
      |          <p><span style="color: #db3e39;">Móc Câu Thái Nguyên 2026<br /></span></p>
      |          <p><span>Robustní, ale elegantní zelený čaj s příjemně hořko-sladkou chutí a vůní připomínající trávu, hrášek, Pak Choi a kukuřici, s velmi dlouhou a lehce slanou dochutí.</span></p>
      |          <hr />
      |          <p><span><strong>Původ:</strong> Thái Nguyên, Vietnam<br /><strong>Odrůda:</strong> Trung Du – vypěstováno ze semínek<br /></span><span><strong>Sklizeň:</strong>&nbsp;Březen 2026<br /><strong>Druh podle zpracování:</strong> Zelený čaj</span></p>
      |        </div>
      |      </div>
      |    </div>
      |  </body>
      |</html>
      |""".stripMargin

  private def withProductContent(content: String): String =
    sampleHtml.replace(
      "<div class=\"p-detail-inner\">",
      content + "\n<div class=\"p-detail-inner\">"
    )

  private def pricePage(price: String): String =
    withProductContent(
      s"""<select data-parameter-name="Balení" data-parameter-id="42">
         |  <option value="50">357 g cake</option>
         |  <option value="32">50 g loose tea</option>
         |  <option value="71">25 g loose tea</option>
         |</select>
         |<strong class="price-final">
         |  <span class="price-final-holder 42-50">9600 Kč</span>
         |  <span class="price-final-holder no-display 42-32">$price</span>
         |  <span class="price-final-holder 42-71">740 Kč</span>
         |  <span class="price-final-holder default-variant">od 444 Kč</span>
         |</strong>""".stripMargin
    )

  private def descriptionPage(description: String, separator: String): String =
    s"""<html><body>
       |  <div class="p-detail">
       |    <meta itemprop="name" content="Sample tea" />
       |    <div class="p-short-description">
       |      <p><span>Sample name</span></p>
       |      $description
       |      $separator
       |      <p><strong>Druh:</strong> Zelený čaj</p>
       |      <hr />
       |      <p>Not part of the description.</p>
       |    </div>
       |  </div>
       |</body></html>""".stripMargin

  def spec = suite("Meetea parser")(
    test("uses the 50 g package's price to calculate an exact CZK-per-gram domain value") {
      val cases = List(
        "1\u00a0480,00 Kč" -> "29.6",
        "1341.0798 Kč"     -> "26.821596",
        "500 Kč"           -> "10",
        "0 Kč"             -> "0"
      )
      ZIO.foreach(cases) { (packagePrice, expected) =>
        parseMeeteaTea(pricePage(packagePrice), sampleUrl).map { listing =>
          assertTrue(listing.info.pricePerGram.map(_.value).contains(BigDecimal(expected)))
        }
      }.map(_.reduce(_ && _))
    },
    test("leaves price absent when no 50 g package exists, rather than choosing another size") {
      val html = pricePage("1480 Kč").replace("50 g loose tea", "150 g loose tea")
      parseMeeteaTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.pricePerGram.isEmpty)
      }
    },
    test("fails explicitly for invalid or ambiguous 50 g package prices") {
      val cases = List(
        pricePage("unknown Kč"),
        pricePage("1480 EUR"),
        pricePage("-50 Kč"),
        pricePage(""),
        pricePage("1480 Kč").replace("""data-parameter-id="42"""", """data-parameter-id="""""),
        pricePage("1480 Kč").replace("42-32", "42-99"),
        pricePage("1480 Kč").replace(
          """<option value="32">50 g loose tea</option>""",
          """<option value="32">50 g loose tea</option><option value="33">50 g boxed tea</option>"""
        )
      )
      ZIO.foreach(cases) { html =>
        parseMeeteaTea(html, sampleUrl).flip.map { error =>
          assertTrue(error.message.contains("50 g"))
        }
      }.map(_.reduce(_ && _))
    },
    test("joins all description paragraphs and normalizes whitespace without including metadata") {
      val whitespace = "\r\n\t\u00a0"
      val description =
        s"""<p><span> First${whitespace}paragraph </span><span>with <strong>bold</strong> text.</span></p>
           |<p> Second paragraph <strong>continues</strong><br />here.${whitespace}Last line. </p>""".stripMargin
      ZIO.foreach(List("<hr />", "")) { separator =>
        parseMeeteaTea(descriptionPage(description, separator), sampleUrl).map { listing =>
          assertTrue(
            listing.info.description == Description(
              "First paragraph with bold text. Second paragraph continues here. Last line."
            ),
            listing.info.name == Name("Sample name"),
            listing.info.types == Set(TeaType.GreenTea)
          )
        }
      }.map(_.reduce(_ && _))
    },
    test("fails explicitly when the description is missing or whitespace-only") {
      ZIO.foreach(List("", "<p> \r\n\t&nbsp;<br /></p>")) { description =>
        parseMeeteaTea(descriptionPage(description, "<hr />"), sampleUrl).flip.map { error =>
          assertTrue(error.message.contains("p-short-description"))
        }
      }.map(_.reduce(_ && _))
    },
    test("collects only nonempty labels without tea-type-specific exceptions") {
      val html =
        """<div class="p-short-description">
          |  <p><strong>Other:</strong> value<br />
          |    <strong>Empty:</strong> <br />
          |    <strong>Druh podle zpracování:</strong> &#32;&#9;<br />
          |    <strong>Druh:</strong><br />
          |    <strong>No sibling:</strong></p>
          |</div>""".stripMargin
      ZIO.attempt(Jsoup.parse(html)).orDie.map { doc =>
        assertTrue(parseLabels(doc) == Map("Other" -> "value"))
      }
    },
    test("keeps missing cultivar and empty-primary harvest behavior unchanged") {
      val html = sampleHtml
        .replace("Trung Du – vypěstováno ze semínek", "")
        .replace(
          "<strong>Sklizeň:</strong>&nbsp;Březen 2026<br />",
          "<strong>Sklizeň:</strong><br /><strong>Doba sklizně:</strong> 2014<br />"
        )
      parseMeeteaTea(html, sampleUrl).map { listing =>
        assertTrue(
          listing.info.cultivar.isEmpty,
          listing.info.season.contains(Season.Year(2014))
        )
      }
    },
    test("extracts tea info from meetea-shaped HTML") {
      parseMeeteaTea(sampleHtml, sampleUrl).map { listing =>
        assertTrue(
          listing.info == TeaInfo(
            title = Title("Heritage Green 2026"),
            name = Name("Móc Câu Thái Nguyên 2026"),
            description = Description(
              "Robustní, ale elegantní zelený čaj s příjemně hořko-sladkou chutí a vůní připomínající trávu, hrášek, Pak Choi a kukuřici, s velmi dlouhou a lehce slanou dochutí."
            ),
            types = Set(TeaType.GreenTea),
            vendor = Vendor.Meetea,
            url = sampleUrl,
            season = Some(Season.MonthOfYear(Month.March, 2026)),
            cultivar = Some("Trung Du – vypěstováno ze semínek"),
            origin = Some(Location("Vietnam", "Thái Nguyên")),
            elevation = None,
            brewingInstructions = "N/A",
            inStock = true
          ),
          listing.imageUrls.isEmpty
        )
      }
    },
    test(
      "extracts seven full-size gallery URLs once in order, without the large copy or thumbnails"
    ) {
      val imageUrls = (1 to 7).toList.map { index =>
        s"https://cdn.myshoptet.com/usr/store.meetea.cz/user/shop/big/tea-$index.jpg?x=1024&y=768"
      }
      val thumbnails = (imageUrls :+ imageUrls.head).map { imageUrl =>
        s"""<a class="p-thumbnail" href="${imageUrl.stripPrefix("https:").replace("&", "&amp;")}">
           |  <img src="data:image/svg+xml,placeholder" data-src="/user/shop/related/small.jpg" />
           |</a>""".stripMargin
      }.mkString("\n")
      val gallery =
        s"""<div class="p-image">
           |  <a class="p-main-image" href="${imageUrls.head.replace("x=1024", "x=2048")}">
           |    <img src="${imageUrls.head}" />
           |  </a>
           |</div>
           |<div class="p-thumbnails-inner">$thumbnails</div>""".stripMargin
      parseMeeteaTea(withProductContent(gallery), sampleUrl).map { listing =>
        assertTrue(listing.imageUrls.map(_.encode) == imageUrls)
      }
    },
    test("extracts a single full-size image without thumbnails and resolves its relative URL") {
      val gallery =
        """<div class="p-image">
          |  <a class="p-main-image" href="/user/shop/big/tea.jpg?x=1024&amp;y=768">
          |    <img src="/user/shop/related/small.jpg" alt="" />
          |  </a>
          |</div>""".stripMargin
      parseMeeteaTea(withProductContent(gallery), sampleUrl).map { listing =>
        assertTrue(
          listing.imageUrls.map(_.encode) ==
            List("https://store.meetea.cz/user/shop/big/tea.jpg?x=1024&y=768")
        )
      }
    },
    test("excludes the no-images placeholder on either the shop or CDN host") {
      val placeholders = List(
        "/cms/img/common/missing_images/big.png",
        "https://cdn.myshoptet.com/prj/dist/master/cms/img/common/missing_images/big.png"
      )
      ZIO.foreach(placeholders) { placeholder =>
        val gallery =
          s"""<a class="p-main-image" href="$placeholder"><img src="$placeholder" /></a>"""
        parseMeeteaTea(withProductContent(gallery), sampleUrl).map { listing =>
          assertTrue(listing.imageUrls.isEmpty)
        }
      }.map(_.reduce(_ && _))
    },
    test("fails explicitly for empty, malformed or non-HTTP image links") {
      ZIO.foreach(List("", "https://[", "ftp://example.com/tea.jpg")) { rawUrl =>
        val gallery = s"""<a class="p-main-image" href="$rawUrl"><img src="/tea.jpg" /></a>"""
        parseMeeteaTea(withProductContent(gallery), sampleUrl).flip.map { error =>
          assertTrue(error.message.contains("image"))
        }
      }.map(_.reduce(_ && _))
    },
    test("parses the harvest year from Doba sklizně") {
      val html = sampleHtml
        .replace("Sklizeň:", "Doba sklizně:")
        .replace("Březen 2026", "2014")
      parseMeeteaTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.season.contains(Season.Year(2014)))
      }
    },
    test("prefers Sklizeň when both harvest labels are present") {
      val html = sampleHtml.replace(
        "<strong>Sklizeň:</strong>",
        "<strong>Doba sklizně:</strong> 2014<br /><strong>Sklizeň:</strong>"
      )
      parseMeeteaTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.season.contains(Season.MonthOfYear(Month.March, 2026)))
      }
    },
    test("leaves season empty when neither harvest label is present") {
      val html = sampleHtml.replace("<strong>Sklizeň:</strong>&nbsp;Březen 2026<br />", "")
      parseMeeteaTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.season.isEmpty)
      }
    },
    test("recognizes shu puer within a contextual tea type label") {
      val html = sampleHtml.replace("Zelený čaj", "Tmavý čaj (Shu Puer)")
      parseMeeteaTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.types == Set(TeaType.ShuPuerh))
      }
    },
    test("recognizes Sheng Puer under the shorter Druh label") {
      val html = sampleHtml
        .replace("Druh podle zpracování:", "Druh:")
        .replace("Zelený čaj", "Zrající čaj (Sheng Puer)")
      parseMeeteaTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.types == Set(TeaType.ShengPuerh))
      }
    },
    test(
      "prefers Druh podle zpracování and does not hide an invalid value with the shorter label"
    ) {
      val html = sampleHtml.replace(
        "<strong>Druh podle zpracování:</strong>",
        "<strong>Druh:</strong> Sheng Puer<br /><strong>Druh podle zpracování:</strong>"
      )
      for
        listing <- parseMeeteaTea(html, sampleUrl)
        error   <- parseMeeteaTea(html.replace("Zelený čaj", "Mystery"), sampleUrl).flip
      yield assertTrue(
        listing.info.types == Set(TeaType.GreenTea),
        error == ParseError("unknown tea type: Mystery")
      )
    },
    test("uses the shorter tea-type label when the primary value is empty or missing text") {
      val html = sampleHtml.replace(
        "<strong>Druh podle zpracování:</strong>",
        "<strong>Druh:</strong> Sheng Puer<br /><strong>Druh podle zpracování:</strong>"
      )
      val cases = List(
        html.replace("Zelený čaj", ""),
        html.replace("Zelený čaj", " \t "),
        html.replace(
          "<strong>Druh podle zpracování:</strong> Zelený čaj",
          "<strong>Druh podle zpracování:</strong><br />"
        )
      )
      ZIO.foreach(cases) { page =>
        parseMeeteaTea(page, sampleUrl).map { listing =>
          assertTrue(listing.info.types == Set(TeaType.ShengPuerh))
        }
      }.map(_.reduce(_ && _))
    },
    test("fails when neither tea-type label has a nonempty value") {
      val missing = sampleHtml.replace("<strong>Druh podle zpracování:</strong> Zelený čaj", "")
      val empty = sampleHtml.replace(
        "<strong>Druh podle zpracování:</strong> Zelený čaj",
        "<strong>Druh podle zpracování:</strong><br /><strong>Druh:</strong> "
      )
      ZIO.foreach(List(missing, empty)) { html =>
        parseMeeteaTea(html, sampleUrl).flip.map { error =>
          assertTrue(error == ParseError("missing or empty label: Druh podle zpracování or Druh"))
        }
      }.map(_.reduce(_ && _))
    },
    test("fails with ParseError when the tea type label is ambiguous") {
      val html = sampleHtml.replace("Zelený čaj", "Zelený čaj / Oolong")
      parseMeeteaTea(html, sampleUrl).flip.map { err =>
        assertTrue(err == ParseError("ambiguous tea type: Zelený čaj / Oolong"))
      }
    },
    test("ignores unknown <strong> labels (besides Druh podle zpracování)") {
      parseMeeteaTea(sampleHtml, sampleUrl).map { listing =>
        assertTrue(
          listing.info.season.contains(Season.MonthOfYear(Month.March, 2026))
        )
      }
    },
    test("fails with ParseError when title meta is missing") {
      val html =
        """<html><body>
          |  <div class="p-detail">
          |    <div class="p-short-description">
          |      <p><span>x</span></p>
          |      <p><span>desc</span></p>
          |      <p><strong>Druh podle zpracování:</strong> Zelený čaj</p>
          |    </div>
          |  </div>
          |</body></html>""".stripMargin
      parseMeeteaTea(html, sampleUrl).flip.map { err =>
        assertTrue(err.message.contains("itemprop=name"))
      }
    },
    test("fails with ParseError when tea type label is unknown") {
      val html =
        """
          |<html><body>
          |  <div class="p-detail">
          |    <meta itemprop="name" content="T" />
          |    <div class="p-short-description">
          |      <p><span>N</span></p>
          |      <p><span>desc</span></p>
          |      <p><strong>Druh podle zpracování:</strong> Mystery</p>
          |    </div>
          |  </div>
          |</body></html>
          |""".stripMargin
      parseMeeteaTea(html, sampleUrl).flip.map { err =>
        assertTrue(err.message.contains("Mystery"))
      }
    }
  )
