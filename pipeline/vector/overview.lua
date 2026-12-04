-- Small statewide subset of the outdoor schema.
node_keys = { "place" }
way_keys = { "highway", "natural", "landuse", "waterway" }

local main_rivers = {
    ["Columbia River"]=true, ["Willamette River"]=true, ["Deschutes River"]=true,
    ["Rogue River"]=true, ["Snake River"]=true, ["John Day River"]=true,
    ["Umpqua River"]=true, ["Klamath River"]=true, ["Grande Ronde River"]=true,
    ["Siuslaw River"]=true, ["McKenzie River"]=true, ["Owyhee River"]=true
}

function node_function()
    local place, name = Find("place"), Find("name")
    if name == "" then return end
    if place == "city" or place == "town" then
        local population = tonumber(Find("population")) or 0
        Layer("place", false)
        Attribute("name", name)
        AttributeNumeric("rank", -population)
        MinZoom(place == "city" and (population >= 45000 and 4 or 6) or 7)
    end
end

function way_function()
    local highway = Find("highway")
    local waterway, name = Find("waterway"), Find("name")
    if highway == "motorway" or highway == "trunk" or highway == "primary" then
        Layer("roads", false)
        MinZoom(highway == "motorway" and 4 or highway == "trunk" and 5 or 6)
    end
    if waterway == "river" and name ~= "" then
        Layer("waterway", false)
        MinZoom(main_rivers[name] and 4 or 7)
    end
    if IsClosed() and (Find("natural") == "water" or Find("landuse") == "reservoir" or waterway == "riverbank") then
        Layer("water", true)
    end
end
