package org.oregonlandexplorer

object OregonCounty {
    private val names = listOf(
        "Baker", "Benton", "Clackamas", "Clatsop", "Columbia", "Coos", "Crook", "Curry",
        "Deschutes", "Douglas", "Gilliam", "Grant", "Harney", "Hood River", "Jackson",
        "Jefferson", "Josephine", "Klamath", "Lake", "Lane", "Lincoln", "Linn", "Malheur",
        "Marion", "Morrow", "Multnomah", "Polk", "Sherman", "Tillamook", "Umatilla", "Union",
        "Wallowa", "Wasco", "Washington", "Wheeler", "Yamhill"
    )
    private val codes = names.mapIndexed { index, name ->
        ("41" + (index * 2 + 1).toString().padStart(3, '0')) to name
    }.toMap()

    fun name(fips: String): String? = codes[fips]
}
