package org.oregonlandexplorer

import android.app.Application
import org.oregonlandexplorer.ownership.Resolver

class OwnershipRules : Application() {
    override fun onCreate() {
        super.onCreate()
        resolver = assets.open("ownership-rules.tsv").bufferedReader().use(::Resolver)
    }

    companion object {
        internal lateinit var resolver: Resolver
            private set
    }
}
