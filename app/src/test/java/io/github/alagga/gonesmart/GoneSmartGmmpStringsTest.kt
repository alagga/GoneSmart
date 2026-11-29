package io.github.alagga.gonesmart

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class GoneSmartGmmpStringsTest {
    @Test fun coversAllInstalledGmmp421ResourceLanguages() {
        val languages = (
            "af,am,ar,as,az,be,bg,bn,bs,ca,cs,da,de,el,en,es,et,eu,fa,fi,fil," +
                "fr,gl,gu,he,hi,hr,hu,hy,id,in,is,it,iw,ja,ka,kk,km,kn,ko,ky,lo,lt,lv," +
                "mk,ml,mn,mr,ms,my,nb,ne,nl,or,pa,pl,pt,ro,ru,si,sk,sl,sq,sr,sv,sw," +
                "ta,te,th,tl,tr,uk,ur,uz,vi,zh,zu"
            ).split(",")
        assertEquals(77, languages.distinct().size)
        for (raw in languages) {
            val locale = Locale.forLanguageTag(raw)
            assertTrue("Move: $raw", GoneSmartGmmpStrings.hasMoveTranslation(locale))
            assertTrue("Other Locations: $raw", GoneSmartGmmpStrings.hasOtherLocationsTranslation(locale))
            assertTrue("Creation: $raw", GoneSmartGmmpStrings.hasCreationDialogTranslation(locale))
        }
        val filipino = Locale.forLanguageTag("fil-PH")
        val tagalog = Locale.forLanguageTag("tl-PH")
        assertEquals("Ilipat", GoneSmartGmmpStrings.move(filipino))
        assertEquals(GoneSmartGmmpStrings.otherLocations(tagalog),
            GoneSmartGmmpStrings.otherLocations(filipino))
        assertEquals(GoneSmartGmmpStrings.creationDialog(tagalog, "New folder"),
            GoneSmartGmmpStrings.creationDialog(filipino, "New folder"))
    }

    @Test
    fun includesEveryLanguageCodeFromTheVerifiedGmmp420ResourceTable() {
        // Original tested base.apk exposes 76 distinct locale language
        // codes, including the old Android aliases in/iw for id/he.
        val actualGmmp420 = (
            "af,am,ar,as,az,be,bg,bn,bs,ca,cs,da,de,el,en,es," +
                "et,eu,fa,fi,fr,gl,gu,he,hi,hr,hu,hy,id,in,is,it,iw,ja," +
                "ka,kk,km,kn,ko,ky,lo,lt,lv,mk,ml,mn,mr,ms,my,nb,ne,nl," +
                "or,pa,pl,pt,ro,ru,si,sk,sl,sq,sr,sv,sw,ta,te,th,tl,tr," +
                "uk,ur,uz,vi,zh,zu"
            ).split(",")
        assertEquals(76, actualGmmp420.size)
        for (raw in actualGmmp420) {
            assertTrue(
                "GMMP 4.2.0 language is missing: $raw",
                GoneSmartGmmpStrings.hasMoveTranslation(Locale(raw))
            )
        }
        assertEquals(
            74,
            GoneSmartGmmpStrings.translatedLanguageCodes.size
        )
    }

    @Test fun coversTheVirtualOtherLocationsLabelForEveryGmmp420Language() {
        assertEquals(
            GoneSmartGmmpStrings.translatedLanguageCodes,
            GoneSmartGmmpStrings.translatedOtherLocationsLanguageCodes
        )
        assertEquals(
            "Andere Speicherorte",
            GoneSmartGmmpStrings.otherLocations(Locale.GERMANY)
        )
        assertEquals(
            "Other Locations",
            GoneSmartGmmpStrings.otherLocations(Locale.UK)
        )
        assertEquals(
            "Autres emplacements",
            GoneSmartGmmpStrings.otherLocations(Locale.CANADA_FRENCH)
        )
        assertEquals(
            "Otras ubicaciones",
            GoneSmartGmmpStrings.otherLocations(Locale.forLanguageTag("es-US"))
        )
        assertEquals(
            "מיקומים אחרים",
            GoneSmartGmmpStrings.otherLocations(Locale("iw", "IL"))
        )
        assertEquals(
            "Lokasi Lain",
            GoneSmartGmmpStrings.otherLocations(Locale("in", "ID"))
        )
        assertEquals(
            "Other Locations",
            GoneSmartGmmpStrings.otherLocations(Locale.forLanguageTag("xx-ZZ"))
        )
        assertFalse(
            GoneSmartGmmpStrings.hasOtherLocationsTranslation(
                Locale.forLanguageTag("xx-ZZ")
            )
        )
    }

    @Test
    fun translatedMissingNativeMoveVerbFollowsInstalledGmmpLocale() {
        assertEquals(
            "Verschieben",
            GoneSmartGmmpStrings.move(Locale.GERMANY)
        )
        assertEquals(
            "Move",
            GoneSmartGmmpStrings.move(Locale.UK)
        )
        assertEquals(
            "Déplacer",
            GoneSmartGmmpStrings.move(Locale.CANADA_FRENCH)
        )
        assertEquals(
            "Mover",
            GoneSmartGmmpStrings.move(
                Locale.forLanguageTag("es-US")
            )
        )
        assertEquals(
            "Переместить",
            GoneSmartGmmpStrings.move(
                Locale.forLanguageTag("ru-RU")
            )
        )
        assertEquals(
            "移動",
            GoneSmartGmmpStrings.move(
                Locale.forLanguageTag("zh-TW")
            )
        )
        assertEquals(
            "移动",
            GoneSmartGmmpStrings.move(
                Locale.forLanguageTag("zh-CN")
            )
        )
        assertEquals(
            "移動",
            GoneSmartGmmpStrings.move(
                Locale.forLanguageTag("zh-Hant")
            )
        )
    }

    @Test
    fun legacyAndroidLanguageCodesAndUnsupportedLocaleFallback() {
        assertEquals(
            "העבר",
            GoneSmartGmmpStrings.move(Locale("iw", "IL"))
        )
        assertEquals(
            "Pindahkan",
            GoneSmartGmmpStrings.move(Locale("in", "ID"))
        )
        assertEquals(
            "Flytt",
            GoneSmartGmmpStrings.move(
                Locale.forLanguageTag("no-NO")
            )
        )
        val unsupported = Locale.forLanguageTag("xx-ZZ")
        assertFalse(GoneSmartGmmpStrings.hasMoveTranslation(unsupported))
        assertEquals("Move", GoneSmartGmmpStrings.move(unsupported))
        assertTrue(
            GoneSmartGmmpStrings.hasMoveTranslation(
                Locale.GERMANY
            )
        )
    }

    @Test fun coversCreationDialogFallbackForEveryGmmp420Language() {
        assertEquals(
            GoneSmartGmmpStrings.translatedLanguageCodes,
            GoneSmartGmmpStrings.translatedCreationDialogLanguageCodes
        )
        val actualGmmp420 = (
            "af,am,ar,as,az,be,bg,bn,bs,ca,cs,da,de,el,en,es," +
                "et,eu,fa,fi,fr,gl,gu,he,hi,hr,hu,hy,id,in,is,it,iw,ja," +
                "ka,kk,km,kn,ko,ky,lo,lt,lv,mk,ml,mn,mr,ms,my,nb,ne,nl," +
                "or,pa,pl,pt,ro,ru,si,sk,sl,sq,sr,sv,sw,ta,te,th,tl,tr," +
                "uk,ur,uz,vi,zh,zu"
            ).split(",")
        for (raw in actualGmmp420) {
            assertTrue(
                "Creation-dialog language is missing: $raw",
                GoneSmartGmmpStrings.hasCreationDialogTranslation(Locale(raw))
            )
        }
        assertEquals(
            "Neuer Ordner",
            GoneSmartGmmpStrings.creationDialog(Locale.GERMANY, "New Folder")
        )
        assertEquals(
            "Ordnername",
            GoneSmartGmmpStrings.creationDialog(Locale.GERMANY, "Folder name")
        )
        assertEquals(
            "Neue Playlist",
            GoneSmartGmmpStrings.creationDialog(Locale.GERMANY, "New playlist")
        )
        assertEquals(
            "Erstellen",
            GoneSmartGmmpStrings.creationDialog(Locale.GERMANY, "Create")
        )
        assertEquals(
            "取消",
            GoneSmartGmmpStrings.creationDialog(
                Locale.forLanguageTag("zh-Hant-TW"), "Cancel"
            )
        )
        assertEquals(
            null,
            GoneSmartGmmpStrings.creationDialog(Locale.GERMANY, "Delete")
        )
    }

    @Test fun creationDialogRecognizesMaterialDialogsPhraseVariants() {
        assertEquals(
            "Neuer Ordner",
            GoneSmartGmmpStrings.creationDialog(
                Locale.GERMANY, "Create a new folder"
            )
        )
        assertEquals(
            "Ordnername",
            GoneSmartGmmpStrings.creationDialog(
                Locale.GERMANY, "Enter a folder name"
            )
        )
        assertEquals(
            null,
            GoneSmartGmmpStrings.creationDialog(
                Locale.GERMANY, "New Folder Name"
            )
        )
        assertEquals(
            "Ordnername",
            GoneSmartGmmpStrings.creationInputLabel(
                Locale.GERMANY, "New Folder Name"
            )
        )
        assertEquals(
            "Neue Playlist",
            GoneSmartGmmpStrings.creationDialog(
                Locale.GERMANY, "Create a new playlist"
            )
        )
        assertEquals(
            "Playlistname",
            GoneSmartGmmpStrings.creationDialog(
                Locale.GERMANY, "Enter a playlist name"
            )
        )
        assertEquals(
            null,
            GoneSmartGmmpStrings.creationDialog(
                Locale.GERMANY, "New Playlist Name"
            )
        )
        assertEquals(
            "Playlistname",
            GoneSmartGmmpStrings.creationInputLabel(
                Locale.GERMANY, "New Playlist Name"
            )
        )
    }

}
