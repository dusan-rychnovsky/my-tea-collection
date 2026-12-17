package cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meileaf

import cz.dusanrychnovsky.myteacollection.scraper.domain.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.*

import zio.*
import zio.http.URL
import zio.test.*

object TeaParserSpec extends ZIOSpecDefault:

  private val sampleUrl: URL =
    URL.decode("https://meileaf.com/tea/tea-jtic/").toOption.get

  private val sampleHtml =
    """
      |<html>
      |  <body>
      |    <ol itemscope itemtype="https://schema.org/BreadcrumbList">
      |      <li itemprop="itemListElement" itemscope itemtype="https://schema.org/ListItem">
      |        <a itemprop="item" href="/teas"><span itemprop="name">Tea &amp; Tisanes</span></a>
      |        <meta itemprop="position" content="1" />
      |      </li>
      |      <li itemprop="itemListElement" itemscope itemtype="https://schema.org/ListItem">
      |        <a itemprop="item" href="/teas/white/"><span itemprop="name">White Tea</span></a>
      |        <meta itemprop="position" content="2" />
      |      </li>
      |      <li itemprop="itemListElement" itemscope itemtype="https://schema.org/ListItem">
      |        <a itemprop="item" href="/p/tea-jtic/"><span itemprop="name">Jade Star 9</span></a>
      |        <meta itemprop="position" content="3" />
      |      </li>
      |    </ol>
      |    <h1 class="product-info__title" itemprop="name">Jade Star 9</h1>
      |    <h2 class="product-info__subtitle" itemprop="alternateName">
      |      2008 Bai Mu Dan and Shou Mei
      |    </h2>
      |    <img class="product-image" src="https://meileaf.com/images/tea-jtic.jpg" />
      |    <dl class="product-detail">
      |      <dt class="product-detail__title">SEASON</dt>
      |      <dd itemprop="additionalProperty" itemscope itemtype="https://schema.org/PropertyValue"
      |          class="product-detail__info">
      |        <meta itemprop="name" content="Season">
      |        <span itemprop="value" class="squiggle">Spring 2008</span>
      |      </dd>
      |      <dt class="product-detail__title">CULTIVAR</dt>
      |      <dd itemprop="additionalProperty" itemscope itemtype="https://schema.org/PropertyValue"
      |          class="product-detail__info">
      |        <meta itemprop="name" content="Cultivar">
      |        <span itemprop="value" class="squiggle">Da Bai</span>
      |      </dd>
      |      <dt class="product-detail__title">ORIGIN</dt>
      |      <dd itemprop="additionalProperty" itemscope itemtype="https://schema.org/PropertyValue"
      |          class="product-detail__info">
      |        <meta itemprop="name" content="Origin">
      |        <span itemprop="value" class="squiggle">Fuding, Fujian, China</span>
      |      </dd>
      |      <dt class="product-detail__title">ELEVATION</dt>
      |      <dd itemprop="additionalProperty" itemscope itemtype="https://schema.org/PropertyValue"
      |          class="product-detail__info">
      |        <meta itemprop="name" content="Elevation">
      |        <span itemprop="value" class="squiggle">900m approx</span>
      |      </dd>
      |    </dl>
      |  </body>
      |</html>
      |""".stripMargin

  private def withGallery(gallery: String): String =
    sampleHtml.replace(
      "</body>",
      s"""<div class="product-info__gallery"><div class="image-gallery">$gallery</div></div></body>"""
    )

  def spec = suite("Meileaf parser")(
    test("extracts ordered full-size gallery URLs without placeholders, thumbnails or duplicates") {
      val firstImage = "https://meileaf.com/uploaded/first.jpg?x=730&y=730"
      val gallery =
        s"""<img class="image-gallery__main image-gallery__main--active"
           |     data-image-src="/uploaded/first.jpg?x=730&amp;y=730" src="$firstImage" />
           |<img class="image-gallery__main" data-image-src="//cdn.meileaf.com/second.jpg"
           |     src="/uploaded/resource-placeholder.jpg" />
           |<img class="image-gallery__main" data-image-src="https://cdn.meileaf.com/third.webp"
           |     src="/uploaded/resource-placeholder.jpg" />
           |<img class="image-gallery__main" data-image-src="${firstImage.replace("&", "&amp;")}"
           |     src="/uploaded/resource-placeholder.jpg" />
           |<a class="image-gallery__thumbnail-link" href="#">
           |  <img class="image-gallery__thumbnail-image" src="/uploaded/first-small.jpg" />
           |</a>""".stripMargin
      val html = withGallery(gallery).replace(
        "</body>",
        """<div class="image-gallery">
          |  <img class="image-gallery__main" data-image-src="/unrelated.jpg" src="/unrelated.jpg" />
          |</div></body>""".stripMargin
      )
      parseMeileafTea(html, sampleUrl).map { listing =>
        assertTrue(
          listing.imageUrls.map(_.encode) ==
            List(
              firstImage,
              "https://cdn.meileaf.com/second.jpg",
              "https://cdn.meileaf.com/third.webp"
            )
        )
      }
    },
    test("fails explicitly for empty, malformed or non-HTTP gallery image URLs") {
      ZIO.foreach(List("", "https://[", "ftp://example.com/image.jpg")) { rawUrl =>
        val gallery =
          s"""<img class="image-gallery__main" data-image-src="$rawUrl" src="/fallback.jpg" />"""
        parseMeileafTea(withGallery(gallery), sampleUrl).flip.map { error =>
          assertTrue(error.message.contains("image"))
        }
      }.map(_.reduce(_ && _))
    },
    test("extracts tea info from meileaf-shaped HTML") {
      parseMeileafTea(sampleHtml, sampleUrl).map { listing =>
        assertTrue(
          listing.info == TeaInfo(
            title = Title("Jade Star 9"),
            name = Name("2008 Bai Mu Dan and Shou Mei"),
            description = Description("N/A"),
            types = Set(TeaType.WhiteTea),
            vendor = Vendor.MeiLeaf,
            url = sampleUrl,
            season = Some(Season.SeasonOfYear(SeasonName.Spring, 2008)),
            cultivar = Some("Da Bai"),
            origin = Some(Location("China", "Fujian", "Fuding")),
            elevation = Some(Elevation(900)),
            brewingInstructions = "N/A",
            inStock = true
          ),
          listing.imageUrls.isEmpty
        )
      }
    },
    test("recognizes a tea type within a contextual breadcrumb") {
      val html = sampleHtml.replace("White Tea", "Loose leaf (WHITE TEA)")
      parseMeileafTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.types == Set(TeaType.WhiteTea))
      }
    },
    test("recognizes the Raw PuErh Tea breadcrumb as Sheng Puerh") {
      val html = sampleHtml.replace("White Tea", "Raw PuErh Tea")
      parseMeileafTea(html, sampleUrl).map { listing =>
        assertTrue(listing.info.types == Set(TeaType.ShengPuerh))
      }
    },
    test("fails with ParseError when the tea type breadcrumb is ambiguous") {
      val html = sampleHtml.replace("White Tea", "White Tea / Oolong")
      parseMeileafTea(html, sampleUrl).flip.map { err =>
        assertTrue(err == ParseError("ambiguous tea type: White Tea / Oolong"))
      }
    },
    test("leaves missing details as None") {
      val html =
        """<html><body>
          |  <ol itemscope itemtype="https://schema.org/BreadcrumbList">
          |    <li><span itemprop="name">Tea &amp; Tisanes</span></li>
          |    <li><span itemprop="name">White Tea</span></li>
          |    <li><span itemprop="name">T</span></li>
          |  </ol>
          |  <h1 class="product-info__title">T</h1>
          |  <h2 class="product-info__subtitle">N</h2>
          |  <dl class="product-detail"></dl>
          |</body></html>""".stripMargin
      parseMeileafTea(html, sampleUrl).map { listing =>
        val info = listing.info
        assertTrue(
          info.title == Title("T"),
          info.name == Name("N"),
          info.types == Set(TeaType.WhiteTea),
          info.season.isEmpty,
          info.cultivar.isEmpty,
          info.origin.isEmpty,
          info.elevation.isEmpty
        )
      }
    },
    test("fails with ParseError when title is missing") {
      val html =
        """<html><body>
          |  <ol itemscope itemtype="https://schema.org/BreadcrumbList">
          |    <li><span itemprop="name">Tea &amp; Tisanes</span></li>
          |    <li><span itemprop="name">White Tea</span></li>
          |    <li><span itemprop="name">X</span></li>
          |  </ol>
          |  <h2 class="product-info__subtitle">x</h2>
          |</body></html>""".stripMargin
      parseMeileafTea(html, sampleUrl).flip.map { err =>
        assertTrue(err.message.contains("product-info__title"))
      }
    },
    test("parses elevation from common textual shapes") {
      def htmlWith(elev: String) =
        s"""<html><body>
           |  <ol itemscope itemtype="https://schema.org/BreadcrumbList">
           |    <li><span itemprop="name">Tea &amp; Tisanes</span></li>
           |    <li><span itemprop="name">White Tea</span></li>
           |    <li><span itemprop="name">X</span></li>
           |  </ol>
           |  <h1 class="product-info__title">T</h1>
           |  <h2 class="product-info__subtitle">N</h2>
           |  <dl class="product-detail">
           |    <dd>
           |      <meta itemprop="name" content="Elevation">
           |      <span itemprop="value">$elev</span>
           |    </dd>
           |  </dl>
           |</body></html>""".stripMargin
      for
        a <- parseMeileafTea(htmlWith("900m approx"), sampleUrl)
        b <- parseMeileafTea(htmlWith("1200m"), sampleUrl)
        c <- parseMeileafTea(htmlWith("900"), sampleUrl)
        d <- parseMeileafTea(htmlWith("approx 1500m"), sampleUrl)
        e <- parseMeileafTea(htmlWith("no data"), sampleUrl)
      yield assertTrue(
        a.info.elevation.contains(Elevation(900)),
        b.info.elevation.contains(Elevation(1200)),
        c.info.elevation.contains(Elevation(900)),
        d.info.elevation.contains(Elevation(1500)),
        e.info.elevation.isEmpty
      )
    },
    test("fails with ParseError when tea type breadcrumb is unknown") {
      val html =
        """<html><body>
          |  <ol itemscope itemtype="https://schema.org/BreadcrumbList">
          |    <li><span itemprop="name">Tea &amp; Tisanes</span></li>
          |    <li><span itemprop="name">Mystery Tea</span></li>
          |    <li><span itemprop="name">X</span></li>
          |  </ol>
          |  <h1 class="product-info__title">T</h1>
          |  <h2 class="product-info__subtitle">N</h2>
          |  <dl class="product-detail"></dl>
          |</body></html>""".stripMargin
      parseMeileafTea(html, sampleUrl).flip.map { err =>
        assertTrue(err.message.contains("Mystery Tea"))
      }
    }
  )
