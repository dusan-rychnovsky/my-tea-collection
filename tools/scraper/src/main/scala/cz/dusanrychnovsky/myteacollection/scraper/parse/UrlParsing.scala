package cz.dusanrychnovsky.myteacollection.scraper.parse

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError

import zio.http.{Scheme, URL}

import java.util.Locale

final case class UrlError(message: String) extends ScraperError

def parseHttpUrl(rawUrl: String): Either[UrlError, URL] =
  for
    decoded <- URL.decode(rawUrl)
      .left.map(error => UrlError(s"invalid URL '$rawUrl': ${error.getMessage}"))
    // zio-http 3.0.1 decodes mixed-case HTTP(S) as Scheme.Custom; normalize for TLS:
    // https://github.com/zio/zio-http/blob/v3.0.1/zio-http/shared/src/main/scala/zio/http/Scheme.scala#L76-L80
    scheme <- decoded.scheme
      .filter(_ => decoded.isAbsolute)
      .map(_.encode)
      .collect {
        case value if value.equalsIgnoreCase("http")  => Scheme.HTTP
        case value if value.equalsIgnoreCase("https") => Scheme.HTTPS
      }
      .toRight(UrlError(s"invalid URL '$rawUrl': expected an absolute HTTP(S) URL"))
    host <- decoded.host.filter(_.nonEmpty)
      .toRight(UrlError(s"invalid URL '$rawUrl': missing host"))
  yield decoded.scheme(scheme).host(host.toLowerCase(Locale.ROOT))
    .port(decoded.port.getOrElse(if scheme == Scheme.HTTPS then 443 else 80))
