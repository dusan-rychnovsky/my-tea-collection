package cz.dusanrychnovsky.myteacollection.scraper.parse

import org.jsoup.Jsoup
import scala.jdk.CollectionConverters.*
import zio.test.*

object HtmlParsingSpec extends ZIOSpecDefault:

  def spec = suite("HTML extraction")(
    test("extracts normalized element text and decoded attributes as Either values") {
      val doc = Jsoup.parse(
        """<div id="tea" data-label="  Tea &amp; leaves  "> Tea <em>leaves</em> </div>"""
      )
      assertTrue(
        parseElementText(doc, "#tea") == Right("Tea leaves"),
        parseAttributeText(doc, "#tea", "data-label") == Right("Tea & leaves")
      )
    },
    test("returns typed failures for missing or blank text and attributes") {
      val doc = Jsoup.parse("""<div id="blank"> </div><div id="tea">Tea</div>""")
      assertTrue(
        parseElementText(doc, "#missing").swap.exists(_.message.contains("#missing")),
        parseElementText(doc, "#blank").swap.exists(_.message.contains("#blank")),
        parseAttributeText(doc, "#tea", "missing").swap.exists(_.message.contains("#tea"))
      )
    },
    test("resolves image URL attributes in order and accepts an empty gallery") {
      val doc = Jsoup.parse(
        """<a href="/first.jpg?x=1&amp;y=2"></a><a href="//cdn.example.com/second.png"></a>""",
        "https://example.com/tea/"
      )
      val result = parseImageUrls(doc.select("a").asScala.toList, "href")
      assertTrue(
        result.map(_.map(_.encode)) == Right(List(
          "https://example.com/first.jpg?x=1&y=2",
          "https://cdn.example.com/second.png"
        )),
        parseImageUrls(Nil, "href") == Right(Nil)
      )
    },
    test("reports the first invalid image rather than a later URL failure") {
      val doc = Jsoup.parse(
        """<a href=""></a><a href="ftp://example.com/second.jpg"></a>""",
        "https://example.com/tea/"
      )
      assertTrue(
        parseImageUrls(doc.select("a").asScala.toList, "href") ==
          Left(ParseError("missing or empty image href"))
      )
    }
  )
