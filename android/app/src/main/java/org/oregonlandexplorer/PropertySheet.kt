package org.oregonlandexplorer

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.doOnLayout
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior

internal class PropertySheet(
    private val activity: AppCompatActivity,
    private val mapFrame: CoordinatorLayout,
    private val onClose: () -> Unit
) {
    private val ink = Color.rgb(26, 37, 32)
    private val muted = Color.rgb(74, 85, 79)
    private val background = Color.rgb(249, 251, 248)
    private val panel = column().apply {
        visibility = View.GONE
        background = GradientDrawable().apply {
            setColor(this@PropertySheet.background)
            cornerRadii = floatArrayOf(dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), dp(22).toFloat(), 0f, 0f, 0f, 0f)
        }
        elevation = dp(12).toFloat()
        clipToOutline = true
    }
    private val behavior = BottomSheetBehavior<LinearLayout>().apply { isHideable = true }
    private var expansionCallback: BottomSheetBehavior.BottomSheetCallback? = null
    private val header = column()
    private val content = column().apply { setPadding(dp(20), 0, dp(20), dp(16)) }
    private val scrolling = NestedScrollView(activity).apply {
        addView(content)
        isFillViewport = true
    }

    val isOpen get() = panel.visibility == View.VISIBLE
    val expandedHeight get() = (mapFrame.height * 0.50f).toInt()

    init {
        ViewCompat.setAccessibilityPaneTitle(panel, "Property inspection")
        panel.addView(header)
        panel.addView(scrolling, LinearLayout.LayoutParams(-1, 0, 1f))
        mapFrame.addView(panel, CoordinatorLayout.LayoutParams(-1, -2).apply { behavior = this@PropertySheet.behavior })
        behavior.addBottomSheetCallback(object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                if (newState == BottomSheetBehavior.STATE_HIDDEN && isOpen) onClose()
            }
        })
    }

    fun hide() {
        panel.visibility = View.GONE
        expansionCallback?.let { behavior.removeBottomSheetCallback(it) }
        expansionCallback = null
        header.removeAllViews()
        content.removeAllViews()
    }

    fun show(details: PropertyDetails, chooseBoundary: (() -> Unit)?, place:String, depth:String, age:String?, parcels:Boolean, publicLand:Boolean) {
        header.removeAllViews()
        content.removeAllViews()
        val title = when {
            details.hasParcel -> "Property details"
            details.land.isNotEmpty() -> "Public-land records"
            else -> "Selected location"
        }
        val headerRow = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(4), dp(4), dp(4))
        }
        val summary = column().apply { setPadding(dp(4), dp(2), 0, dp(2)) }
        val titleView = label(title, 13f, muted)
        ViewCompat.setAccessibilityHeading(titleView, true)
        summary.addView(titleView)
        val headline = label(details.headline, 19f, Color.parseColor(details.color), bold = true)
        headline.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_info_details, 0, 0, 0)
        headline.compoundDrawablePadding = dp(5)
        headline.compoundDrawableTintList = ColorStateList.valueOf(Color.parseColor(details.color))
        summary.addView(headline)
        headerRow.addView(summary, LinearLayout.LayoutParams(0, -2, 1f))
        val expand = iconButton(android.R.drawable.arrow_down_float, "Collapse property details") {
            behavior.state = if (behavior.state == BottomSheetBehavior.STATE_COLLAPSED)
                BottomSheetBehavior.STATE_EXPANDED else BottomSheetBehavior.STATE_COLLAPSED
        }
        headerRow.addView(expand)
        headerRow.addView(iconButton(android.R.drawable.ic_menu_close_clear_cancel, "Close property details", onClose))
        header.addView(headerRow)
        val expandState = object : BottomSheetBehavior.BottomSheetCallback() {
            override fun onSlide(bottomSheet: View, slideOffset: Float) = Unit
            override fun onStateChanged(bottomSheet: View, newState: Int) {
                if (newState == BottomSheetBehavior.STATE_COLLAPSED || newState == BottomSheetBehavior.STATE_EXPANDED) {
                    val collapsed = newState == BottomSheetBehavior.STATE_COLLAPSED
                    scrolling.importantForAccessibility =
                        if (collapsed) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    expand.setImageResource(if (collapsed) android.R.drawable.arrow_up_float else android.R.drawable.arrow_down_float)
                    expand.contentDescription = if (collapsed) "Expand property details" else "Collapse property details"
                }
            }
        }
        expansionCallback?.let { behavior.removeBottomSheetCallback(it) }
        expansionCallback = expandState
        behavior.addBottomSheetCallback(expandState)
        scrolling.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO

        if (details.assessorOwners.isNotEmpty()) {
            row(if (details.assessorOwners.size == 1) "Assessor owner" else "Assessor owners",
                details.assessorOwners.joinToString("\n"))
        }
        row("Location",place)
        row("Modeled snow",depth)
        if(age!=null) note("$age · NOAA regional estimate, conditions vary")
        if(!details.hasParcel) note(if(parcels) "No parcel record at this point" else "Parcel layer off")
        if(details.land.isEmpty()) note(if(publicLand) "No public-land record here" else "Public-land layer off")
        if (details.reportedParties.isNotEmpty()) {
            row("Reported ownership parties", details.reportedParties.joinToString("\n"))
            note("The source does not specify party roles.")
        }
        if (details.mailingContacts.isNotEmpty()) {
            row("Care-of mailing contacts", details.mailingContacts.joinToString("\n"))
        }
        details.historicalOwner?.let { row("Historical owner", it) }
        if (details.pointOwners.isNotEmpty()) {
            row("Reported landowner", details.pointOwners.joinToString("\n") {
                if (it.name.equals("private", ignoreCase = true)) "Private owner (name unavailable)" else it.name
            })
        }
        details.ownershipSummary?.let { note(it) }
        details.recreation.takeIf { it.isNotEmpty() }?.let {
            row("Public recreation area", it.joinToString("\n") { notice -> notice.name })
        }
        details.nearbyRecreation?.let {
            row("Nearby recreation", it.name)
            note(it.access)
        }
        row("Public access", details.access, android.R.drawable.ic_menu_directions)
        if (details.hasParcel) {
            val area = details.acres?.let {
                if (it < .005) "<0.01 acres" else String.format(java.util.Locale.getDefault(), "%,.2f acres", it)
            }
            row("Parcel area", if (area != null && details.acreageCalculated) "$area (calculated)" else area ?: "Unavailable")
        }
        details.county?.let { row("County", it) }
        details.sites.takeIf { it.isNotEmpty() }?.let { row("Property or park", it.joinToString("\n")) }
        details.management.takeIf { it.isNotEmpty() }?.let { row("Management", it.joinToString("\n")) }
        details.ownedOrManaged.takeIf { it.isNotEmpty() }?.let { row("Owned or managed", it.joinToString("\n")) }
        details.administrative.takeIf { it.isNotEmpty() }?.let { row("Administrative boundary", it.joinToString("\n")) }
        chooseBoundary?.let { action("Select public-land boundary", it) }

        if (details.technical.isNotEmpty()) {
            val technical = label(details.technical, 14f, muted).apply {
                visibility = View.GONE
                setTextIsSelectable(true)
                setPadding(0, 0, 0, dp(8))
            }
            val toggle = action("Technical details")
            toggle.setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.arrow_down_float, 0, 0, 0)
            toggle.setOnClickListener {
                val open = technical.visibility != View.VISIBLE
                technical.visibility = if (open) View.VISIBLE else View.GONE
                toggle.setCompoundDrawablesWithIntrinsicBounds(
                    if (open) android.R.drawable.arrow_up_float else android.R.drawable.arrow_down_float, 0, 0, 0)
                ViewCompat.setStateDescription(toggle, if (open) "Expanded" else "Collapsed")
                if (open) scrolling.post { scrolling.smoothScrollTo(0, toggle.top) }
            }
            content.addView(technical)
        }
        scrolling.scrollTo(0, 0)
        panel.layoutParams = panel.layoutParams.apply { height = expandedHeight }
        panel.visibility = View.VISIBLE
        header.doOnLayout {
            behavior.peekHeight = header.height
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
        }
    }

    private fun row(key: String, value: String, icon: Int = 0) {
        content.addView(label("$key: $value", 15f, ink).apply {
            setPadding(0, dp(4), 0, dp(4))
            if (icon != 0) {
                setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0)
                compoundDrawablePadding = dp(6)
                compoundDrawableTintList = ColorStateList.valueOf(muted)
            }
        })
    }

    private fun note(text: String) {
        content.addView(label(text, 13f, muted).apply { setPadding(0, dp(2), 0, dp(4)) })
    }

    private fun action(text: String, click: (() -> Unit)? = null) = Button(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
        this.text = text
        isAllCaps = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        setTextColor(Color.rgb(31, 92, 69))
        click?.let { setOnClickListener { it() } }
        content.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    private fun iconButton(icon: Int, description: String, click: () -> Unit) =
        ImageButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(ink)
            contentDescription = description
            setOnClickListener { click() }
        }

    private fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}
