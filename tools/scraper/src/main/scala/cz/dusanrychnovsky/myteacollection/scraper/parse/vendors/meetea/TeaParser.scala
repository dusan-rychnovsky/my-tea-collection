package cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meetea

import cz.dusanrychnovsky.myteacollection.scraper.domain.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.*
import org.jsoup.Jsoup
import org.jsoup.nodes.{Document, TextNode}

import scala.jdk.CollectionConverters.*
import scala.util.Try
import zio.*
import zio.http.*

private def parseLabels(doc: Document): Map[String, String] =
  doc.select("div.p-short-description strong").asScala.flatMap { strong =>
    val label = strong.text.stripSuffix(":").trim
    val value = Option(strong.nextSibling).collect { case t: TextNode => cleanText(t.text) }
    value.filter(_.nonEmpty).map(text => label -> text)
  }.toMap

private def getTeaType(labels: Map[String, String]): Either[ParseError, TeaType] =
  for
    teaTypeVal <- labels.get("Druh podle zpracování").orElse(labels.get("Druh"))
      .toRight(ParseError("missing or empty label: Druh podle zpracování or Druh"))
    teaType <- lookupTeaType(teaTypeVal)
  yield teaType

private def parsePricePerGram(doc: Document): Either[ParseError, Option[PricePerGram]] =
  val packages = doc
    .select("""div.p-detail select[data-parameter-name="Balení"] option""")
    .asScala
    .filter(_.text.matches("(?iU)50\\s*g(?:\\s.*)?"))
    .toList
  packages match
    case Nil => Right(None)
    case option :: Nil =>
      val parameterId = option.closest("select").attr("data-parameter-id").trim
      val optionId    = option.attr("value").trim
      for
        _ <- Either.cond(
          parameterId.nonEmpty && optionId.nonEmpty,
          (),
          ParseError("missing 50 g package variant identifier")
        )
        variantClass = s"$parameterId-$optionId"
        rawPrice <- parseElement(
          doc,
          "div.p-detail .price-final",
          block =>
            block.select(".price-final-holder").asScala
              .find(_.hasClass(variantClass))
              .map(_.text)
        ).left.map(error => ParseError(s"50 g price: ${error.message}"))
        normalizedPrice = rawPrice.replaceAll("(?U)\\s+", "")
        _ <- Either.cond(
          normalizedPrice.endsWith("Kč"),
          (),
          ParseError(s"50 g price must be in CZK: $rawPrice")
        )
        packagePrice <- Try(BigDecimal(normalizedPrice.stripSuffix("Kč").replace(',', '.')))
          .toEither.left.map(error =>
            ParseError(s"invalid 50 g price '$rawPrice': ${error.getMessage}")
          )
        price <- PricePerGram.fromCzk(packagePrice / 50)
          .toRight(ParseError(s"negative 50 g price: $rawPrice"))
      yield Some(price)
    case _ => Left(ParseError("ambiguous 50 g package"))

private def parseDescription(doc: Document): Either[ParseError, String] =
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

private def parseMeeteaImageUrls(doc: Document): Either[ParseError, List[URL]] =
  val thumbnails = doc.select("div.p-detail a.p-thumbnail")
  val links =
    if thumbnails.isEmpty then doc.select("div.p-detail a.p-main-image")
    else thumbnails
  parseImageUrls(links.asScala.toList, "href")
    .map(_.filterNot(_.path.encode.contains("/cms/img/common/missing_images/")).distinct)

def parseMeeteaTea(html: String, url: URL): IO[ParseError, TeaListing] =
  ZIO.attempt(Jsoup.parse(html, url.encode)).orDie.flatMap { doc =>
    ZIO.fromEither {
      for
        title       <- parseAttributeText(doc, "div.p-detail meta[itemprop=name]", "content")
        name        <- parseElementText(doc, "div.p-short-description p:first-of-type span")
        description <- parseDescription(doc)
        labels = parseLabels(doc)
        teaType      <- getTeaType(labels)
        imageUrls    <- parseMeeteaImageUrls(doc)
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
    }
  }
