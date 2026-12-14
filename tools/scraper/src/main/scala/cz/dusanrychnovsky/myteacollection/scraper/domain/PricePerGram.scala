package cz.dusanrychnovsky.myteacollection.scraper.domain

/** A non-negative tea price in CZK per gram. */
opaque type PricePerGram = BigDecimal

object PricePerGram:
  def fromCzk(amountPerGram: BigDecimal): Option[PricePerGram] =
    Option.when(amountPerGram >= 0)(amountPerGram)

  extension (price: PricePerGram) def value: BigDecimal = price
