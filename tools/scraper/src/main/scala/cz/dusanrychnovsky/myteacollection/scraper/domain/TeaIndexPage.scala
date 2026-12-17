package cz.dusanrychnovsky.myteacollection.scraper.domain

import zio.http.URL

final case class TeaIndexPage(teaUrls: List[URL], nextPage: Option[URL])
