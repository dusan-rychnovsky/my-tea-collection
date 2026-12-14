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
    teaType   <- getTeaType(labels)
    imageUrls <- parseImageUrls(doc)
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
      price = "N/A",
      brewingInstructions = "N/A",
      inStock = true
    ),
    imageUrls = imageUrls
  )
