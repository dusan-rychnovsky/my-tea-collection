package cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meetea

import cz.dusanrychnovsky.myteacollection.scraper.domain.{TeaIndexEntry, Title}

import zio.*
import zio.http.URL
import zio.test.*

object IndexParserSpec extends ZIOSpecDefault:

  private val indexUrl = URL.decode("https://store.meetea.cz/novinky/").toOption.get

  private def card(href: String, titleHtml: String = "Product"): String =
    s"""<div class="product" data-micro="product">
       |  <a href="$href"><img src="/small.jpg" /></a>
       |  <a class="name" data-micro="url" href="$href">$titleHtml</a>
       |</div>""".stripMargin

  private def page(products: String, extra: String = ""): String =
    s"""<html><body><div id="products" class="products">$products</div>$extra</body></html>"""

  def spec = suite("Meetea index parser")(
    test("extracts canonical tea URLs in listing order, ignoring teaware and unrelated links") {
      val html = page(
        card("/polozeleny-caj/oolong/?utm_source=news#photos") +
          card("//store.meetea.cz/sheng-puer/aged/") +
          card("/keramika/gaiwan/") +
          card("/polozeleny-caj/oolong/") +
          card("../caj/handmade/"),
        """<nav><a href="/shu-puer/">Category</a></nav>
          |<div class="recommended-products">
          |  <a class="name" href="/shu-puer/recommended/">Not in the index</a>
          |</div>""".stripMargin
      )
      parseMeeteaIndex(html, indexUrl).map { result =>
        assertTrue(
          result.teas.map(_.url.encode) == List(
            "https://store.meetea.cz/polozeleny-caj/oolong/",
            "https://store.meetea.cz/sheng-puer/aged/",
            "https://store.meetea.cz/caj/handmade/"
          ),
          result.nextPage.isEmpty
        )
      }
    },
    test("extracts displayed titles and retains the first title for a duplicate product URL") {
      val html = page(
        card(
          "/sheng-puer/old-fashioned-2023/?utm_source=news",
          "  Old&nbsp;Fashioned <strong>2023</strong>  "
        ) +
          card("/sheng-puer/old-fashioned-2023/", "Changed title") +
          card("/bily-caj/other/", "White &amp; Gold")
      )
      parseMeeteaIndex(html, indexUrl).map { result =>
        assertTrue(result.teas == List(
          TeaIndexEntry(
            Title("Old Fashioned 2023"),
            URL.decode("https://store.meetea.cz/sheng-puer/old-fashioned-2023/").toOption.get
          ),
          TeaIndexEntry(
            Title("White & Gold"),
            URL.decode("https://store.meetea.cz/bily-caj/other/").toOption.get
          )
        ))
      }
    },
    test(
      "excludes only observed non-tea categories, not navigation-only categories"
    ) {
      val paths = List(
        "/bily-caj/white/",
        "/zeleny-caj/green/",
        "/cerveny-caj/red/",
        "/shu-puer/ripe/",
        "/liubao-a-heicha/dark/",
        "/remeslne-caje-od-simona/handmade/",
        "/caje-od-pana-an/handmade/",
        "/deng-shi-hai-i/aged/",
        "/archivni-poklady-1999-a-starsi/aged/",
        "/zluty-caj/yellow/",
        "/gaiwany/gaiwan/",
        "/vaclav-dusek/gaiwan/"
      )
      val excludedPaths = List(
        "/bily-caj/",
        "/zluty-caj/",
        "/keramika/gaiwan/",
        "/talirky-pod-konvicku/plate/"
      )
      val html = page((paths ++ excludedPaths).map(href => card(href)).mkString)
      parseMeeteaIndex(html, indexUrl).map { result =>
        assertTrue(result.teas.map(_.url.encode) == paths.map("https://store.meetea.cz" + _))
      }
    },
    test("accepts an empty listing or one containing only non-tea products") {
      ZIO.foreach(List(page(""), page(card("/keramika/gaiwan/")))) { html =>
        parseMeeteaIndex(html, indexUrl).map(result =>
          assertTrue(result.teas.isEmpty, result.nextPage.isEmpty)
        )
      }.map(_.reduce(_ && _))
    },
    test("rejects missing or changed listing markup and missing or invalid product links") {
      val inputs = List(
        "<html><body>Maintenance</body></html>"           -> "missing Meetea product listing",
        page("Maintenance")                               -> "no product cards",
        page("<article>Changed product markup</article>") -> "no product cards",
        page("""<div class="product"><a href="/shu-puer/tea/">Tea</a></div>""") ->
          "missing Meetea product name link",
        page(card(""))                                    -> "empty index link",
        page(card("/shu-puer/tea/", " \n&nbsp; "))        -> "missing or empty Meetea product name",
        page(card("ftp://store.meetea.cz/shu-puer/tea/")) -> "absolute HTTP(S)",
        page(card("https://other.example/shu-puer/tea/")) -> "same origin"
      )
      ZIO.foreach(inputs) { (html, diagnostic) =>
        parseMeeteaIndex(html, indexUrl).flip.map(error =>
          assertTrue(error.message.contains(diagnostic))
        )
      }.map(_.reduce(_ && _))
    },
    test("resolves and deduplicates next-page links while preserving their query parameters") {
      val next = "/novinky/strana-2/?order=-date"
      val html = page(
        card("/shu-puer/tea/"),
        s"""<link rel="next" href="$next" />
           |<div class="pagination"><a class="next" href="$next">Next</a></div>
           |<div class="recommended-products"><a class="next" href="#">Not pagination</a></div>""".stripMargin
      )
      parseMeeteaIndex(html, indexUrl).map { result =>
        assertTrue(result.nextPage.map(_.encode).contains("https://store.meetea.cz" + next))
      }
    },
    test("ignores disabled pagination, and rejects ambiguous or off-site next-page links") {
      for
        disabled <- parseMeeteaIndex(
          page(
            "",
            """<div class="pagination">
          |<a class="next disabled" href="#">Next</a></div>""".stripMargin
          ),
          indexUrl
        )
        ambiguous <- parseMeeteaIndex(
          page(
            "",
            """<link rel="next" href="/novinky/strana-2/" />
            |<a rel="next" href="/novinky/strana-3/">Next</a>""".stripMargin
          ),
          indexUrl
        ).flip
        foreign <- parseMeeteaIndex(
          page("", """<a rel="next" href="https://other.example/novinky/">Next</a>"""),
          indexUrl
        ).flip
      yield assertTrue(
        disabled.nextPage.isEmpty,
        ambiguous.message.contains("ambiguous"),
        foreign.message.contains("same origin")
      )
    }
  )
