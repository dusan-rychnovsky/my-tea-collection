package cz.dusanrychnovsky.myteacollection.scraper.parse

import cz.dusanrychnovsky.myteacollection.scraper.domain.*

import zio.test.*

object TeaTypeVocabularySpec extends ZIOSpecDefault:

  def spec = suite("teaTypeVocabulary")(
    test("looks up an English label") {
      assertTrue(lookupTeaType("Green Tea").contains(TeaType.GreenTea))
    },
    test("looks up a Czech label") {
      assertTrue(lookupTeaType("Zelený čaj").contains(TeaType.GreenTea))
    },
    test("recognizes raw puerh as Sheng Puerh, including Mei Leaf's contextual label") {
      assertTrue(
        lookupTeaType("raw puerh").contains(TeaType.ShengPuerh),
        lookupTeaType("Raw PuErh Tea").contains(TeaType.ShengPuerh)
      )
    },
    test("recognizes ripened tea as Shu Puerh") {
      assertTrue(
        lookupTeaType("Ripened Tea").contains(TeaType.ShuPuerh),
        lookupTeaType("RIPENED TEA").contains(TeaType.ShuPuerh),
        lookupTeaType("Shu Puerh (Ripened Tea)").contains(TeaType.ShuPuerh)
      )
    },
    test("is case insensitive") {
      assertTrue(
        lookupTeaType("green tea").contains(TeaType.GreenTea),
        lookupTeaType("GREEN TEA").contains(TeaType.GreenTea),
        lookupTeaType("ZELENÝ ČAJ").contains(TeaType.GreenTea)
      )
    },
    test("matches whole names inside contextual labels") {
      assertTrue(
        lookupTeaType("Tmavý čaj (Shu Puer)").contains(TeaType.ShuPuerh),
        lookupTeaType("Tmavý čaj (SHU PUERH)").contains(TeaType.ShuPuerh),
        lookupTeaType("Zrající čaj (Sheng Puer)").contains(TeaType.ShengPuerh),
        lookupTeaType("Premium [WHITE TEA] selection").contains(TeaType.WhiteTea),
        lookupTeaType("Čaj: ZELENÝ ČAJ (jarní)").contains(TeaType.GreenTea)
      )
    },
    test("accepts repeated names and aliases for the same type") {
      assertTrue(
        lookupTeaType("Green Tea / zelený čaj / GREEN TEA").contains(TeaType.GreenTea),
        lookupTeaType("Shu Puer / Shu Puerh").contains(TeaType.ShuPuerh),
        lookupTeaType("Sheng Puer / SHENG PUERH / Raw PuErh").contains(TeaType.ShengPuerh)
      )
    },
    test("rejects labels naming distinct tea types") {
      assertTrue(
        lookupTeaType("Green Tea / Oolong") ==
          Left(ParseError("ambiguous tea type: Green Tea / Oolong")),
        lookupTeaType("Dark Tea (Shu Puerh)") ==
          Left(ParseError("ambiguous tea type: Dark Tea (Shu Puerh)"))
      )
    },
    test("does not match inside larger words, including Unicode words") {
      assertTrue(
        lookupTeaType("Flavoured tea") == Left(ParseError("unknown tea type: Flavoured tea")),
        lookupTeaType("Unripened Tea") == Left(ParseError("unknown tea type: Unripened Tea")),
        lookupTeaType("čajoolong") == Left(ParseError("unknown tea type: čajoolong")),
        lookupTeaType("oolongčaj") == Left(ParseError("unknown tea type: oolongčaj"))
      )
    },
    test("returns ParseError for unknown labels") {
      assertTrue(lookupTeaType("Mystery Tea") == Left(ParseError("unknown tea type: Mystery Tea")))
    }
  )
