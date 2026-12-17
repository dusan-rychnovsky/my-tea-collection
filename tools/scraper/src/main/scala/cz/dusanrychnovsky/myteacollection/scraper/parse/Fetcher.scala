package cz.dusanrychnovsky.myteacollection.scraper.parse

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError

import zio.*
import zio.http.*

enum HttpError extends ScraperError:
  case RequestFailed(cause: Throwable)
  case UnexpectedStatus(url: URL, status: Status)

  def message: String = this match
    case RequestFailed(cause)          => s"http failure: ${cause.getMessage}"
    case UnexpectedStatus(url, status) => s"http failure: GET ${url.encode} returned ${status.code}"

def fetch(url: URL): ZIO[Client, HttpError, String] =
  for
    response <- ZClient.batched(Request.get(url)).mapError(HttpError.RequestFailed(_))
    _ <- ZIO.fail(HttpError.UnexpectedStatus(url, response.status))
      .unless(response.status.isSuccess)
    body <- response.body.asString.mapError(HttpError.RequestFailed(_))
  yield body
