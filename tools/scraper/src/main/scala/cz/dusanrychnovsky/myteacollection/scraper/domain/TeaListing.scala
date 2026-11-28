package cz.dusanrychnovsky.myteacollection.scraper.domain

import zio.http.URL

final case class TeaListing(info: TeaInfo, imageUrls: List[URL])
