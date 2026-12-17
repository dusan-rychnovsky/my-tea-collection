package cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meileaf

import cz.dusanrychnovsky.myteacollection.scraper.domain.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.*
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

import scala.jdk.CollectionConverters.*
import zio.*
import zio.http.*

private val elevationDigits = """\d+""".r

private def parseElevation(raw: String): Option[Elevation] =
  elevationDigits.findFirstIn(raw).flatMap(_.toIntOption).map(Elevation(_))

private def parseDetails(doc: Document): Map[String, String] =
  doc.select("dl.product-detail dd").asScala.flatMap { dd =>
    for
      nameEl  <- Option(dd.selectFirst("meta[itemprop=name]"))
      valueEl <- Option(dd.selectFirst("span[itemprop=value]"))
    yield nameEl.attr("content") -> valueEl.text.trim
  }.toMap

private def parseBreadcrumbs(doc: Document): List[String] =
  doc
    .select("ol[itemtype$=BreadcrumbList] li span[itemprop=name]")
    .asScala
    .map(_.text.trim)
    .toList

def parseMeileafTea(html: String, url: URL): IO[ParseError, TeaListing] =
  ZIO.attempt(Jsoup.parse(html, url.encode)).orDie.flatMap { doc =>
    ZIO.fromEither {
      for
        title <- parseElementText(doc, "h1.product-info__title")
        name  <- parseElementText(doc, "h2.product-info__subtitle")
        details         = parseDetails(doc)
        breadcrumbNames = parseBreadcrumbs(doc)
        teaTypeName <-
          breadcrumbNames.lift(1).toRight(ParseError("missing tea type in breadcrumbs"))
        teaType <- lookupTeaType(teaTypeName)
        imageUrls <- parseImageUrls(
          doc.select("div.product-info__gallery img.image-gallery__main").asScala.toList,
          "data-image-src"
        )
      yield TeaListing(
        info = TeaInfo(
          title = Title(title),
          name = Name(name),
          description = Description("N/A"),
          types = Set(teaType),
          vendor = Vendor.MeiLeaf,
          url = url,
          season = details.get("Season").flatMap(parseSeason),
          cultivar = details.get("Cultivar"),
          origin = details.get("Origin").flatMap(parseLocation),
          elevation = details.get("Elevation").flatMap(parseElevation),
          brewingInstructions = "N/A",
          inStock = true
        ),
        imageUrls = imageUrls.distinct
      )
    }
  }
