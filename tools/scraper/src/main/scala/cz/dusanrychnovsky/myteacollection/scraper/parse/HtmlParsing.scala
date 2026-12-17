package cz.dusanrychnovsky.myteacollection.scraper.parse

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError

import org.jsoup.nodes.{Document, Element}
import zio.http.{Scheme, URL}

final case class ParseError(message: String) extends ScraperError

private[parse] def cleanText(s: String): String =
  s.replace(' ', ' ').trim

def parseElementText(doc: Document, selector: String): Either[ParseError, String] =
  parseElement(doc, selector, el => Option(el.text))

def parseAttributeText(
  doc: Document,
  selector: String,
  attribute: String
): Either[ParseError, String] =
  parseElement(doc, selector, el => Option(el.attr(attribute)))

private[parse] def parseImageUrl(element: Element, attribute: String): Either[ParseError, URL] =
  val rawUrl = element.attr(attribute).trim
  for
    _ <- Either.cond(rawUrl.nonEmpty, (), ParseError(s"missing or empty image $attribute"))
    imageUrl <- URL.decode(element.absUrl(attribute))
      .left.map(error => ParseError(s"invalid image URL '$rawUrl': ${error.getMessage}"))
    _ <- Either.cond(
      imageUrl.isAbsolute && imageUrl.host.exists(_.nonEmpty) &&
        imageUrl.scheme.exists(scheme => scheme == Scheme.HTTP || scheme == Scheme.HTTPS),
      (),
      ParseError(s"invalid image URL '$rawUrl': expected an absolute HTTP(S) URL")
    )
  yield imageUrl

private[parse] def parseImageUrls(
  elements: List[Element],
  attribute: String
): Either[ParseError, List[URL]] =
  elements.foldLeft[Either[ParseError, List[URL]]](Right(Nil)) { (result, element) =>
    for
      urls <- result
      url  <- parseImageUrl(element, attribute)
    yield url :: urls
  }.map(_.reverse)

def parseElement(
  doc: Document,
  selector: String,
  extract: Element => Option[String]
): Either[ParseError, String] =
  Option(doc.selectFirst(selector))
    .flatMap(extract)
    .map(cleanText)
    .filter(_.nonEmpty)
    .toRight(ParseError(s"missing or empty extract: [$extract] for element: [$selector]"))
