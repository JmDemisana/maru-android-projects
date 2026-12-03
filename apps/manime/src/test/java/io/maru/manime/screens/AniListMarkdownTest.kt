package io.maru.manime.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AniListMarkdownTest {

    @Test
    fun parsesAniListImagesCenterSpoilersAndYouTube() {
        val raw = """
            ~~~
            ## Season Finale Hype!
            img220(https://cdn.example.com/shizuku.jpg)
            ~~~

            ~!Aoi Kiriya wins the stage!!~

            youtube(https://youtu.be/dQw4w9WgXcQ)
        """.trimIndent()

        val blocks = parseAniListMarkdown(raw)
        assertEquals(3, blocks.size)

        val center = blocks[0] as AniListMdBlock.CenterGroup
        assertEquals(2, center.children.size)
        val heading = center.children[0] as AniListMdBlock.Heading
        assertEquals(2, heading.level)
        assertEquals("Season Finale Hype!", heading.text)
        val img = center.children[1] as AniListMdBlock.Image
        assertEquals("https://cdn.example.com/shizuku.jpg", img.url)
        assertEquals(220, img.widthPx)

        val spoiler = blocks[1] as AniListMdBlock.Spoiler
        assertEquals("Aoi Kiriya wins the stage!", spoiler.innerMarkdown)

        val yt = blocks[2] as AniListMdBlock.YouTube
        assertEquals("dQw4w9WgXcQ", yt.videoId)
    }

    @Test
    fun parsesInlineFormattingLinksMentionsAndSpoilers() {
        val nodes = parseAniListInline(
            "Hey @MaruSenpai check **Pastel*Palettes*** and ~~old~~ [AniList](https://anilist.co) ~!secret!~"
        )
        assertTrue(nodes.any { it is AniListInlineNode.Mention && it.username == "MaruSenpai" })
        assertTrue(nodes.any { it is AniListInlineNode.Bold })
        assertTrue(nodes.any { it is AniListInlineNode.Strike })
        assertTrue(nodes.any { it is AniListInlineNode.Link && it.label == "AniList" && it.url == "https://anilist.co" })
        assertTrue(nodes.any { it is AniListInlineNode.InlineSpoiler && it.text == "secret" })
    }

    @Test
    fun normalizesHtmlTagsAndEntitiesCleanly() {
        val blocks = parseAniListMarkdown("<b>Hello</b> &amp; <i>World</i><br><a href=\"https://anilist.co\">Site</a>")
        assertEquals(1, blocks.size)
        val para = blocks[0] as AniListMdBlock.Paragraph
        val inline = parseAniListInline(para.text)
        assertTrue(inline.any { it is AniListInlineNode.Bold })
        assertTrue(inline.any { it is AniListInlineNode.Italic })
        assertTrue(inline.any { it is AniListInlineNode.Link && it.url == "https://anilist.co" })
        assertTrue(para.text.contains("&"))
    }

    @Test
    fun parsesLinkedGifAndMarkdownImages() {
        val raw = "[img220(https://files.catbox.moe/dance.gif)](https://anilist.co/anime/1)"
        val blocks = parseAniListMarkdown(raw)
        assertEquals(1, blocks.size)
        val img = blocks[0] as AniListMdBlock.Image
        assertEquals("https://files.catbox.moe/dance.gif", img.url)
        assertEquals(220, img.widthPx)
        assertEquals("https://anilist.co/anime/1", img.linkUrl)
    }

    @Test
    fun composesPostBodyWithUploadedPhotosAndGifs() {
        assertEquals(
            "Episode 12 was peak!\n\nimg420(https://files.catbox.moe/peak.gif)",
            composeAniListPostBody("Episode 12 was peak!", listOf("https://files.catbox.moe/peak.gif"))
        )
        assertEquals(
            "img280(https://files.catbox.moe/1.jpg)\nimg280(https://files.catbox.moe/2.gif)",
            composeAniListPostBody("", listOf("https://files.catbox.moe/1.jpg", "https://files.catbox.moe/2.gif"))
        )
    }
}
