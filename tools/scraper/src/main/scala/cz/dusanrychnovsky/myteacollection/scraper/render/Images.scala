package cz.dusanrychnovsky.myteacollection.scraper.render

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError

import zio.*
import zio.http.*

import java.nio.file.{Files, Path, StandardOpenOption}

final case class ImageError(url: URL, reason: String) extends ScraperError:
  def message: String = s"image download failed at '${url.encode}': $reason"

def downloadImages(urls: List[URL], directory: Path): ZIO[Client, ImageError, Unit] =
  ZIO.foreachDiscard(urls.zipWithIndex) { (url, index) =>
    for
      response <-
        ZClient.batched(Request.get(url)).mapError(error => ImageError(url, error.getMessage))
      _ <- ZIO
        .fail(ImageError(url, s"HTTP ${response.status.code}"))
        .unless(response.status.isSuccess)
      mediaType = response.header(Header.ContentType).map(_.mediaType)
      extension <- ZIO
        .fromOption(
          mediaType.filter(_.mainType.equalsIgnoreCase("image")).flatMap(
            _.fileExtensions.headOption
          )
        )
        .orElseFail(ImageError(
          url,
          s"missing or unsupported image Content-Type: ${mediaType.fold("<missing>")(_.fullType)}"
        ))
      body <- response.body.asChunk.mapError(error => ImageError(url, error.getMessage))
      path = directory.resolve(f"${index + 1}%02d.$extension")
      _ <- ZIO
        .attemptBlocking(Files.write(path, body.toArray, StandardOpenOption.CREATE_NEW))
        .mapError(error => ImageError(url, s"cannot write '$path': ${error.getMessage}"))
    yield ()
  }
