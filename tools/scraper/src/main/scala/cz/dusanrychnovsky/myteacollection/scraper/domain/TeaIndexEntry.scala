package cz.dusanrychnovsky.myteacollection.scraper.domain

import zio.http.URL

final case class TeaIndexEntry(title: Title, url: URL)
