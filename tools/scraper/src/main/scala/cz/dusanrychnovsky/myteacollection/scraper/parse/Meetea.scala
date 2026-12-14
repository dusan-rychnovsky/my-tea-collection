package cz.dusanrychnovsky.myteacollection.scraper.parse

import cz.dusanrychnovsky.myteacollection.scraper.domain.*
import org.jsoup.Jsoup
import org.jsoup.nodes.{Document, TextNode}

import scala.jdk.CollectionConverters.*
import zio.*
import zio.http.*

private def parseLabels(doc: Document): Map[String, String] =
  doc.select("div.p-short-description strong").asScala.flatMap { strong =>
    val label = strong.text.stripSuffix(":").trim
    val value = Option(strong.nextSibling).collect { case t: TextNode => cleanText(t.text) }
    value.filter(_.nonEmpty).map(text => label -> text)
  }.toMap

private def getTeaType(labels: Map[String, String]): IO[ParseError, TeaType] =
  for
    teaTypeVal <- ZIO
      .fromOption(labels.get("Druh podle zpracování").orElse(labels.get("Druh")))
      .orElseFail(ParseError("missing or empty label: Druh podle zpracování or Druh"))
    teaType <- resolveTeaType(teaTypeVal)
  yield teaType

private def parsePricePerGram(doc: Document): IO[ParseError, Option[PricePerGram]] =
  val packages = doc
    .select("""div.p-detail select[data-parameter-name="Balení"] option""")
    .asScala
    .filter(_.text.matches("(?iU)50\\s*g(?:\\s.*)?"))
    .toList
  packages match
    case Nil => ZIO.none
    case option :: Nil =>
      val parameterId = option.closest("select").attr("data-parameter-id").trim
      val optionId    = option.attr("value").trim
      for
        _ <- ZIO
          .fail(ParseError("missing 50 g package variant identifier"))
          .when(parameterId.isEmpty || optionId.isEmpty)
        variantClass = s"$parameterId-$optionId"
        rawPrice <- parseElement(
          doc,
          "div.p-detail .price-final",
          block =>
            block.select(".price-final-holder").asScala
              .find(_.hasClass(variantClass))
              .map(_.text)
        ).mapError(error => ParseError(s"50 g price: ${error.message}"))
        normalizedPrice = rawPrice.replaceAll("(?U)\\s+", "")
        _ <- ZIO
          .fail(ParseError(s"50 g price must be in CZK: $rawPrice"))
          .unless(normalizedPrice.endsWith("Kč"))
        packagePrice <- ZIO
          .attempt(BigDecimal(normalizedPrice.stripSuffix("Kč").replace(',', '.')))
          .mapError(error => ParseError(s"invalid 50 g price '$rawPrice': ${error.getMessage}"))
        price <- ZIO
          .fromOption(PricePerGram.fromCzk(packagePrice / 50))
          .orElseFail(ParseError(s"negative 50 g price: $rawPrice"))
      yield Some(price)
    case _ => ZIO.fail(ParseError("ambiguous 50 g package"))

private def parseDescription(doc: Document): IO[ParseError, String] =
  parseElement(
    doc,
    "div.p-short-description",
    block =>
      Some(
        block.children.asScala
          .dropWhile(_.tagName != "p")
          .drop(1)
          .takeWhile(element =>
            element.tagName == "p" &&
              !element.select("strong").asScala.exists(_.text.trim.endsWith(":"))
          )
          .map(_.text)
          .mkString(" ")
          .replaceAll("(?U)\\s+", " ")
      )
  )

private def parseImageUrls(doc: Document): IO[ParseError, List[URL]] =
  val thumbnails = doc.select("div.p-detail a.p-thumbnail")
  val links =
    if thumbnails.isEmpty then doc.select("div.p-detail a.p-main-image")
    else thumbnails
  ZIO.foreach(links.asScala.toList)(link => parseImageUrl(link, "href"))
    .map(_.filterNot(_.path.encode.contains("/cms/img/common/missing_images/")).distinct)

def parseMeeteaTea(html: String, url: URL): IO[ParseError, TeaListing] =
  for
    doc         <- ZIO.attempt(Jsoup.parse(html, url.encode)).orDie
    title       <- parseAttributeText(doc, "div.p-detail meta[itemprop=name]", "content")
    name        <- parseElementText(doc, "div.p-short-description p:first-of-type span")
    description <- parseDescription(doc)
    labels = parseLabels(doc)
    teaType      <- getTeaType(labels)
    imageUrls    <- parseImageUrls(doc)
    pricePerGram <- parsePricePerGram(doc)
  yield TeaListing(
    info = TeaInfo(
      title = Title(title),
      name = Name(name),
      description = Description(description),
      types = Set(teaType),
      vendor = Vendor.Meetea,
      url = url,
      origin = labels.get("Původ").flatMap(parseLocation),
      cultivar = labels.get("Odrůda"),
      season = labels.get("Sklizeň").orElse(labels.get("Doba sklizně")).flatMap(parseSeason),
      elevation = None,
      pricePerGram = pricePerGram,
      brewingInstructions = "N/A",
      inStock = true
    ),
    imageUrls = imageUrls
  )
