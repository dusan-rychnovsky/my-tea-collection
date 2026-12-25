package cz.dusanrychnovsky.myteacollection.scraper.modes.index

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError
import cz.dusanrychnovsky.myteacollection.scraper.domain.{TeaIndexEntry, TeaIndexPage}
import cz.dusanrychnovsky.myteacollection.scraper.parse.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meetea.parseMeeteaIndex

import zio.*
import zio.http.{Client, URL}

final case class UnsupportedIndexVendorError(host: String) extends ScraperError:
  def message: String = s"index scraping is not supported for host: $host"

private def scrapeIndexPage(
  url: URL
): ZIO[Client, HttpError | ParseError | UnsupportedIndexVendorError, TeaIndexPage] =
  url.host match
    case Some("store.meetea.cz") => fetch(url).flatMap(parseMeeteaIndex(_, url))
    case _ => ZIO.fail(UnsupportedIndexVendorError(url.host.getOrElse("<unknown>")))

private def crawlIndex(
  url: URL,
  visited: Set[URL]
): ZIO[Client, HttpError | ParseError | UnsupportedIndexVendorError, List[TeaIndexEntry]] =
  for
    _ <-
      ZIO.fail(ParseError(s"index pagination cycle at ${url.encode}")).when(visited.contains(url))
    page <- scrapeIndexPage(url)
    remaining <- page.nextPage match
      case None       => ZIO.succeed(Nil)
      case Some(next) => crawlIndex(next, visited + url)
  yield page.teas ++ remaining

def scrapeIndex(
  url: URL,
  seen: Set[URL]
): ZIO[Client, HttpError | ParseError | UnsupportedIndexVendorError, List[TeaIndexEntry]] =
  crawlIndex(url.copy(fragment = None), Set.empty)
    .map(_.distinctBy(_.url).filterNot(tea => seen.contains(tea.url)))
