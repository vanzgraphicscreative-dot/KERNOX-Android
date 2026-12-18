package com.aimbuddy

/**
 * Where KERNOX lives on GitHub, and where the original AimBuddy project lives.
 *
 * KERNOX is based on AimBuddy (https://github.com/1337Xcode/AimBuddy), whose license requires
 * visible attribution and a link to the original repository. The owner and repository below are
 * KERNOX's own GitHub home; set them back to the upstream project only to test upstream behaviour.
 */
object Project {
    const val OWNER = "vanzgraphicscreative-dot"
    const val REPOSITORY = "KERNOX-Android"
    const val BRANCH = "main"

    /** The original project KERNOX is based on. Keep this credit visible. */
    const val UPSTREAM_OWNER = "1337Xcode"
    const val UPSTREAM_REPOSITORY = "AimBuddy"
    const val UPSTREAM_BRANCH = "master"
    const val UPSTREAM_URL = "https://github.com/$UPSTREAM_OWNER/$UPSTREAM_REPOSITORY"

    /** True while OWNER/REPOSITORY still point at the upstream project instead of KERNOX's own repo. */
    val usesUpstreamRepository: Boolean
        get() = OWNER == UPSTREAM_OWNER && REPOSITORY == UPSTREAM_REPOSITORY

    const val URL = "https://github.com/$OWNER/$REPOSITORY"
    const val LICENSE_URL = "$URL/blob/$BRANCH/LICENSE"

    /** The guide to getting Shizuku running, for a phone that does not have it yet. */
    val SHIZUKU_GUIDE_URL: String
        get() = "${if (usesUpstreamRepository) UPSTREAM_URL else URL}/blob/$BRANCH/docs/ShizukuSetup.md"

    /** The project's published releases, which the app reads to see whether there is a newer version. */
    const val RELEASES_URL = "https://api.github.com/repos/$OWNER/$REPOSITORY/releases?per_page=10"

    /** The page of those releases, where a person downloads one by hand. */
    const val RELEASES_PAGE_URL = "$URL/releases"

    /** Where the model store's files are served from: the repository's `model` folder. */
    val STORE_URL: String
        get() = "https://raw.githubusercontent.com/$OWNER/$REPOSITORY/$BRANCH/model"
}
