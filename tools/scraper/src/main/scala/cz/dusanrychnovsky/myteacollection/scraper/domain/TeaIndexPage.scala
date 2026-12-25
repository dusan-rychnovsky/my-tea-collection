package cz.dusanrychnovsky.myteacollection.scraper.domain

import zio.http.URL

final case class TeaIndexPage(teas: List[TeaIndexEntry], nextPage: Option[URL])
