package cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meetea

import cz.dusanrychnovsky.myteacollection.scraper.domain.TeaIndexPage
import cz.dusanrychnovsky.myteacollection.scraper.parse.*

import org.jsoup.Jsoup
import org.jsoup.nodes.{Document, Element}
import zio.*
import zio.http.{QueryParams, URL}

import scala.jdk.CollectionConverters.*

private val nonTeaCategories = Set(
  "keramika",
  "talirky-pod-konvicku"
)

private def parseIndexLink(element: Element, pageUrl: URL): Either[ParseError, URL] =
  for
    _ <- Either.cond(
      element.attr("href").trim.nonEmpty,
      (),
      ParseError("missing or empty index link href")
    )
    url <- parseHttpUrl(element.absUrl("href")).left.map(error => ParseError(error.message))
    _ <- Either.cond(
      url.host == pageUrl.host && url.scheme == pageUrl.scheme && url.port == pageUrl.port,
      (),
      ParseError(s"index link must stay on the same origin: ${url.encode}")
    )
  yield url.copy(fragment = None)

private def isTeaUrl(url: URL): Boolean =
  url.path.encode.stripPrefix("/").split("/").toList match
    case category :: product :: _ => !nonTeaCategories.contains(category) && product.nonEmpty
    case _                        => false

private def parseProductLinks(doc: Document, pageUrl: URL): Either[ParseError, List[URL]] =
  for
    products <- Option(doc.selectFirst("#products"))
      .toRight(ParseError("missing Meetea product listing: #products"))
    cards = products.select(".product").asScala.toList
    _ <- Either.cond(
      cards.nonEmpty || (products.children.isEmpty && products.text.isEmpty),
      (),
      ParseError("no product cards in non-empty Meetea product listing")
    )
    urls <- cards.foldLeft[Either[ParseError, List[URL]]](Right(Nil)) { (result, card) =>
      for
        urls <- result
        link <- Option(card.selectFirst("a.name"))
          .toRight(ParseError("missing Meetea product name link"))
        url <- parseIndexLink(link, pageUrl)
      yield url.copy(queryParams = QueryParams.empty) :: urls
    }
  yield urls.reverse.filter(isTeaUrl).distinct

private def parseNextPage(doc: Document, pageUrl: URL): Either[ParseError, Option[URL]] =
  val links = doc.select(
    "link[rel=next], a[rel=next], .pagination a.next:not(.disabled):not([aria-disabled=true])"
  ).asScala.toList
  links.foldLeft[Either[ParseError, List[URL]]](Right(Nil)) { (result, link) =>
    for
      urls <- result
      url  <- parseIndexLink(link, pageUrl)
    yield url :: urls
  }.flatMap { urls =>
    urls.distinct match
      case Nil         => Right(None)
      case next :: Nil => Right(Some(next))
      case _           => Left(ParseError("ambiguous Meetea next-page links"))
  }

def parseMeeteaIndex(html: String, url: URL): IO[ParseError, TeaIndexPage] =
  ZIO.attempt(Jsoup.parse(html, url.encode)).orDie.flatMap { doc =>
    ZIO.fromEither {
      for
        teaUrls <- parseProductLinks(doc, url)
        next    <- parseNextPage(doc, url)
      yield TeaIndexPage(teaUrls, next)
    }
  }
