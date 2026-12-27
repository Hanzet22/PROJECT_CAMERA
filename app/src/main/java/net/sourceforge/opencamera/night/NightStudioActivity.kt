package net.sourceforge.opencamera.night

import androidx.appcompat.app.AppCompatActivity

/**
 * CI-bisect probe (2026-12-27): the full NightStudioActivity implementation
 * is temporarily replaced by this minimal stub to localize the PR #4 build
 * failure (two ~55 s runs; with org.gradle.caching=true everything except
 * the new night sources comes FROM-CACHE, so a fast failure points at the
 * incremental compile of the new Kotlin files). The full implementation is
 * preserved in the PR #4 diff (commit e0966ef) and is restored immediately
 * after the failing file is identified.
 */
class NightStudioActivity : AppCompatActivity()
