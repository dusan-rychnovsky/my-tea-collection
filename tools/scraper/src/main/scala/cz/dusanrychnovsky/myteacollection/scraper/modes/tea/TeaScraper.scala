package cz.dusanrychnovsky.myteacollection.scraper.modes.tea

import cz.dusanrychnovsky.myteacollection.scraper.ScraperError
import cz.dusanrychnovsky.myteacollection.scraper.domain.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.*
import cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meetea.parseMeeteaTea
import cz.dusanrychnovsky.myteacollection.scraper.parse.vendors.meileaf.parseMeileafTea

import zio.*
import zio.http.*

final case class UnsupportedVendorError(host: String) extends ScraperError:
  def message: String = s"no vendor registered for host: $host"

def scrapeTea(url: URL): ZIO[Client, HttpError | ParseError | UnsupportedVendorError, TeaListing] =
  url.host match
    case Some("meileaf.com")     => fetch(url).flatMap(parseMeileafTea(_, url))
    case Some("store.meetea.cz") => fetch(url).flatMap(parseMeeteaTea(_, url))
    case _ => ZIO.fail(UnsupportedVendorError(url.host.getOrElse("<unknown>")))
