package cz.dusanrychnovsky.myteacollection.scraper.parse

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError

import org.jsoup.nodes.{Document, Element}
import zio.*
import zio.http.{Scheme, URL}

final case class ParseError(message: String) extends ScraperError

private[parse] def cleanText(s: String): String =
  s.replace(' ', ' ').trim

def parseElementText(doc: Document, selector: String): IO[ParseError, String] =
  parseElement(doc, selector, el => Option(el.text))

def parseAttributeText(doc: Document, selector: String, attribute: String): IO[ParseError, String] =
  parseElement(doc, selector, el => Option(el.attr(attribute)))

private[parse] def parseImageUrl(element: Element, attribute: String): IO[ParseError, URL] =
  val rawUrl = element.attr(attribute).trim
  for
    _ <- ZIO.fail(ParseError(s"missing or empty image $attribute")).when(rawUrl.isEmpty)
    imageUrl <- ZIO
      .fromEither(URL.decode(element.absUrl(attribute)))
      .mapError(error => ParseError(s"invalid image URL '$rawUrl': ${error.getMessage}"))
    _ <- ZIO
      .fail(ParseError(s"invalid image URL '$rawUrl': expected an absolute HTTP(S) URL"))
      .unless(
        imageUrl.isAbsolute && imageUrl.host.exists(_.nonEmpty) &&
          imageUrl.scheme.exists(scheme => scheme == Scheme.HTTP || scheme == Scheme.HTTPS)
      )
  yield imageUrl

def parseElement(
  doc: Document,
  selector: String,
  extract: Element => Option[String]
): IO[ParseError, String] =
  ZIO
    .fromOption(
      Option(doc.selectFirst(selector))
        .flatMap(extract)
        .map(cleanText)
        .filter(_.nonEmpty)
    )
    .orElseFail(ParseError(s"missing or empty extract: [$extract] for element: [$selector]"))
