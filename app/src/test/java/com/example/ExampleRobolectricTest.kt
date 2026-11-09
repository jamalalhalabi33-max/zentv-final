package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

  @Test
  fun `launch MainActivity`() {
    val activity = org.robolectric.Robolectric.buildActivity(MainActivity::class.java).setup().get()
    org.junit.Assert.assertNotNull(activity)
  }
}
