package org.oregonlandexplorer.ownership;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Resolver {
    public enum Kind { PUBLIC, PRIVATE, TRIBAL, UNKNOWN }
    public enum Role { TITLE, MANAGEMENT, OWNED_OR_MANAGED, ADMINISTRATIVE, HISTORICAL, UNKNOWN }
    public enum Status { CONSISTENT, NAMING, COMPATIBLE, CONTRADICTION, INSUFFICIENT }
    public enum Reason {
        SAME_IDENTITY, SAME_CANONICAL_ENTITY, PRINCIPAL_AND_AGENCY, TITLE_AND_MANAGEMENT,
        DISTINCT_AGENCIES, DIFFERENT_PRINCIPALS, PUBLIC_PRIVATE, NO_COMPARABLE_TITLE,
        UNRESOLVED_NAME, HISTORICAL_ONLY, BOUNDARY_SCOPE, DIFFERENT_INTEREST
    }

    public static final class Entity {
        public final String id, principal, agency, site, category;
        public final Kind kind;
        Entity(String id, String principal, String agency, String site, String category, Kind kind) {
            this.id = id;
            this.principal = principal;
            this.agency = agency;
            this.site = site;
            this.category = category;
            this.kind = kind;
        }
    }

    public static final class Claim {
        public final String name;
        public final Role role;
        public final Kind kind;
        public final Entity entity;
        public final boolean mineralInterest;
        Claim(String name, Role role, Kind kind, Entity entity, boolean mineralInterest) {
            this.name = name;
            this.role = role;
            this.kind = kind;
            this.entity = entity;
            this.mineralInterest = mineralInterest;
        }
    }

    public static final class Comparison {
        public final Status status;
        public final Reason reason;
        Comparison(Status status, Reason reason) {
            this.status = status;
            this.reason = reason;
        }
    }

    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern AGENCY_WORDS = Pattern.compile("\\b(dept|rec|recre|admin|adm|mgmt|div|dist)\\b");
    private static final Pattern FEDERAL = Pattern.compile("^(united states(?: of america)?|u s(?: a| d i| d a)?|usa|usdi|us) ");
    private static final Pattern OREGON = Pattern.compile("^(state of (?:oregon|or)|oregon state of|oregon state|oregon|or) ");
    private static final Pattern LOCAL = Pattern.compile("^(city|town|county) of (.+)$|^(.+) (city|town|county)(?: of)?$");
    private static final Pattern MUNICIPAL_DEPARTMENT = Pattern.compile(
        "^city of (.+) (water bureau|water department|public works department|parks department|fire department)$");
    private static final Pattern FACILITY = Pattern.compile(
        "[a-z0-9 ]+ (?:state airport|state hospital|state library|maintenance facility|operations center)$");
    private static final Pattern MINERAL = Pattern.compile(" (mineral rights|mineral interests?)$");
    private static final Pattern JOINT_SEPARATOR = Pattern.compile(" (and|with) ");
    private static final Pattern ADDRESS = Pattern.compile("(?i)\\s+(?:attn[.:]?|c\\s*/\\s*o)\\s+.+$");
    private static final Pattern CORPORATE = Pattern.compile(" (llc|l l c|llp|l l p|inc|incorporated|corp|corporation|ltd|limited|pllc|lp|l p)$");
    private static final Pattern INSTITUTION = Pattern.compile(" (foundation|association|conservancy|land trust|church|society)$");
    private static final Pattern TRIBAL = Pattern.compile("\\b(tribe|tribes|tribal council|indian nation|indian community)\\b");
    private static final Pattern GOVERNMENT = Pattern.compile(
        "\\b(government|department|bureau|authority|district|municipal|commission|reservation|national forest|state park|state forest|city of|county of|public utility)\\b");
    public static final double BOUNDARY_METRES = 2.0;
    private final Map<String, String> agencyParents = new HashMap<>();
    private final Map<String, Entity> entities = new HashMap<>();
    private final Map<String, Entity> names = new HashMap<>();
    private final Map<String, Entity> cities = new HashMap<>();
    private final Map<String, Entity> counties = new HashMap<>();

    public Resolver(Reader configuration) throws IOException {
        BufferedReader reader = new BufferedReader(configuration);
        if (!"ownership-rules-v1".equals(reader.readLine())) throw new IOException("Unsupported ownership configuration");
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] row = line.split("\\t", -1);
            if ((row.length != 7 && row.length != 8) || !row[0].matches("[a-z0-9:-]+")) {
                throw new IOException("Invalid ownership entity row");
            }
            Entity entity = new Entity(row[0], row[2], row[3], row[4], row[1], Kind.valueOf(row[5]));
            if (entities.put(entity.id, entity) != null) throw new IOException("Duplicate ownership entity");
            if (row.length == 8) agencyParents.put(entity.id, row[7]);
            for (String label : row[6].split("\\|")) {
                String key = normalize(label);
                if (key.isEmpty()) throw new IOException("Empty ownership label");
                Map<String, Entity> index = entity.category.equals("county") ? counties :
                    entity.category.equals("municipal") ? cities : names;
                Entity previous = index.put(key, entity);
                if (previous != null && previous != entity) throw new IOException("Ambiguous ownership label: " + key);
            }
        }
        if (!entities.keySet().containsAll(agencyParents.values())) throw new IOException("Unknown parent agency");
        for (Entity entity : entities.values()) {
            if ((!entity.principal.isEmpty() && !entities.containsKey(entity.principal)) ||
                (!entity.agency.isEmpty() && !entities.containsKey(entity.agency))) {
                throw new IOException("Unknown entity referenced by " + entity.id);
            }
        }
    }

    public static String normalize(String value) {
        if (value == null) return "";
        String nfc = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SEPARATORS.matcher(nfc.replace("&", " and ")).replaceAll(" ").trim();
    }

    public static String usable(String value) {
        switch (normalize(value)) {
            case "": case "unknown": case "not available": case "withheld": case "null": case "na":
            case "n a": case "none": case "not stateowned": case "not state owned": case "redacted":
            case "owner withheld": case "unavailable": return null;
            default: return value.trim();
        }
    }

    private static String expand(String name) {
        Matcher matcher = AGENCY_WORDS.matcher(name);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String word;
            switch (matcher.group()) {
                case "dept": word = "department"; break;
                case "rec": case "recre": word = "recreation"; break;
                case "mgmt": word = "management"; break;
                case "div": word = "division"; break;
                case "dist": word = "district"; break;
                default: word = "administration";
            }
            matcher.appendReplacement(result, word);
        }
        return matcher.appendTail(result).toString();
    }

    public Entity recognize(String value) {
        String name = normalize(usable(value));
        if (name.isEmpty()) return null;
        Entity exact = names.get(name);
        if (exact != null) return exact;
        String candidate = normalize(ADDRESS.matcher(value).replaceFirst(""));
        String expanded = expand(candidate);
        for (String label : new String[]{candidate, expanded}) {
            Entity agency = names.get(label);
            if (agency != null && (label.equals(name) || agency.kind != Kind.PRIVATE)) return agency;
        }
        String federalName = FEDERAL.matcher(expanded).replaceFirst("");
        Entity federal = names.get(federalName);
        if (federal == null && !expanded.equals(federalName)) federal = names.get("us " + federalName);
        if (federal != null && "us".equals(federal.principal)) return federal;
        String stateName = OREGON.matcher(expanded).replaceFirst("");
        Entity state = names.get(stateName);
        if (state == null && !expanded.equals(stateName)) state = names.get("oregon " + stateName);
        if (state != null && "us-or".equals(state.principal)) return state;
        Matcher local = LOCAL.matcher(expanded);
        if (local.matches()) {
            String type = local.group(1) != null ? local.group(1) : local.group(4);
            String place = local.group(2) != null ? local.group(2) : local.group(3);
            Entity entity = (type.equals("county") ? counties : cities).get(place);
            if (entity != null) return entity;
        }
        Matcher department = MUNICIPAL_DEPARTMENT.matcher(expanded);
        if (department.matches()) {
            Entity city = cities.get(department.group(1));
            if (city != null) {
                String id = city.id + ":" + department.group(2).replace(' ', '-');
                return new Entity(id, city.id, id, "", "agency", Kind.PUBLIC);
            }
        }
        Entity facility = attachedFacility(stateName, expanded, "us-or");
        if (facility == null) facility = attachedFacility(federalName, expanded, "us");
        if (facility != null) return facility;
        Matcher joint = JOINT_SEPARATOR.matcher(expanded);
        while (joint.find()) {
            Entity participant = names.get(expanded.substring(0, joint.start()));
            if (participant != null && participant.kind != Kind.PRIVATE) {
                return new Entity("", "", "", "", "unresolved-joint", Kind.UNKNOWN);
            }
        }
        if (name.equals("private")) return new Entity("", "", "", "", "private-unspecified", Kind.PRIVATE);
        if (TRIBAL.matcher(name).find()) return new Entity("", "", "", "", "unresolved-tribal", Kind.UNKNOWN);
        if (CORPORATE.matcher(name).find()) return new Entity("private:" + name, "", "", "", "corporate", Kind.PRIVATE);
        if (INSTITUTION.matcher(name).find()) return new Entity("", "", "", "", "unverified-organization", Kind.UNKNOWN);
        return new Entity("", "", "", "", GOVERNMENT.matcher(expanded).find() ||
            !FEDERAL.matcher(expanded).replaceFirst("").equals(expanded) ||
            !OREGON.matcher(expanded).replaceFirst("").equals(expanded) ? "unresolved-government" : "unclassified",
            Kind.UNKNOWN);
    }

    private Entity attachedFacility(String scoped, String whole, String jurisdiction) {
        if (scoped.equals(whole)) return null;
        for (int cut = scoped.lastIndexOf(' '); cut > 0; cut = scoped.lastIndexOf(' ', cut - 1)) {
            Entity agency = names.get(scoped.substring(0, cut));
            String label = scoped.substring(cut + 1);
            if (agency != null && agency.category.equals("agency") && jurisdiction.equals(agency.principal) &&
                FACILITY.matcher(label).matches()) {
                String site = agency.id + ":" + label.replace(' ', '-');
                return new Entity(site, jurisdiction, agency.id, site, "site", Kind.PUBLIC);
            }
        }
        return null;
    }

    public Claim claim(String name, Role role, String classification) {
        String normalized = normalize(name);
        Matcher rights = MINERAL.matcher(normalized);
        boolean mineralInterest = rights.find();
        Entity entity = recognize(mineralInterest ? normalized.substring(0, rights.start()) : name);
        Kind declared = "public".equalsIgnoreCase(classification) ? Kind.PUBLIC :
            ("private".equalsIgnoreCase(classification) || "individual".equalsIgnoreCase(classification) ||
                "nonprofit".equalsIgnoreCase(classification) || "corporate".equalsIgnoreCase(classification)) ? Kind.PRIVATE :
            "tribal".equalsIgnoreCase(classification) ? Kind.TRIBAL : Kind.UNKNOWN;
        Kind kind = entity != null && entity.kind != Kind.UNKNOWN ? entity.kind : declared;
        if (entity != null && entity.id.isEmpty() && declared == Kind.PRIVATE &&
            ("individual".equalsIgnoreCase(classification) || "nonprofit".equalsIgnoreCase(classification))) {
            String type = classification.toLowerCase(Locale.ROOT);
            entity = new Entity(type + ":" + normalize(name), "", "", "", type, Kind.PRIVATE);
        }
        return new Claim(usable(name), role, kind, entity, mineralInterest);
    }

    public Claim landTitle(String id, String source, String relation, String agency, String feeHolder) {
        if (explicitFee(id, source, relation)) return claim(feeHolder, Role.TITLE, "");
        if ("surface-ownership".equals(relation)) {
            // The inventory identifies the holder via SurfOwner, including agencies of other jurisdictions.
            return claim(agency, Role.TITLE, "");
        }
        return claim(null, Role.UNKNOWN, "");
    }

    public static boolean explicitFee(String id, String source, String relation) {
        return "oregon-odf-management".equals(id) && "management".equals(relation) &&
            "https://services1.arcgis.com/CD5mKowwN6nIaqd8/arcgis/rest/services/library_bnd_or_land_management_2026/FeatureServer/0".equals(source);
    }

    public Claim landRole(String relation, String agency) {
        Role role;
        switch (relation) {
            case "management": role = Role.MANAGEMENT; break;
            case "owned-or-managed": role = Role.OWNED_OR_MANAGED; break;
            case "administrative": role = Role.ADMINISTRATIVE; break;
            default: role = Role.UNKNOWN;
        }
        return claim(agency, role, "");
    }

    public Comparison compare(Claim a, Claim b, boolean sameArea) {
        if (a.role == Role.HISTORICAL || b.role == Role.HISTORICAL) {
            return result(Status.INSUFFICIENT, Reason.HISTORICAL_ONLY);
        }
        if (a.role != Role.TITLE || b.role != Role.TITLE) {
            Claim title = a.role == Role.TITLE ? a : b;
            Claim other = title == a ? b : a;
            if (title.role == Role.TITLE && (other.role == Role.MANAGEMENT || other.role == Role.OWNED_OR_MANAGED)
                    && related(title.entity, other.entity)) {
                return result(Status.COMPATIBLE, Reason.TITLE_AND_MANAGEMENT);
            }
            return result(Status.INSUFFICIENT, Reason.NO_COMPARABLE_TITLE);
        }
        if (a.mineralInterest != b.mineralInterest) {
            return result(Status.INSUFFICIENT, Reason.DIFFERENT_INTEREST);
        }
        if (a.name != null && a.name.equalsIgnoreCase(b.name) && !a.name.equalsIgnoreCase("private")) {
            return result(Status.CONSISTENT, Reason.SAME_IDENTITY);
        }
        if (a.entity != null && b.entity != null && !a.entity.id.isEmpty() && a.entity.id.equals(b.entity.id)) {
            return result(Status.NAMING, Reason.SAME_CANONICAL_ENTITY);
        }
        if (related(a.entity, b.entity)) {
            if (!a.entity.agency.isEmpty() && !b.entity.agency.isEmpty() && !a.entity.agency.equals(b.entity.agency) &&
                    !a.entity.agency.equals(agencyParents.get(b.entity.agency)) &&
                    !b.entity.agency.equals(agencyParents.get(a.entity.agency))) {
                return result(Status.INSUFFICIENT, Reason.DISTINCT_AGENCIES);
            }
            return result(Status.COMPATIBLE, Reason.PRINCIPAL_AND_AGENCY);
        }
        boolean kindsDiffer = a.kind != Kind.UNKNOWN && b.kind != Kind.UNKNOWN && a.kind != b.kind;
        boolean distinct = hasPrincipal(a.entity) && hasPrincipal(b.entity);
        if (kindsDiffer || distinct) {
            return sameArea ? result(Status.CONTRADICTION, kindsDiffer ? Reason.PUBLIC_PRIVATE : Reason.DIFFERENT_PRINCIPALS)
                : result(Status.INSUFFICIENT, Reason.BOUNDARY_SCOPE);
        }
        return result(Status.INSUFFICIENT, Reason.UNRESOLVED_NAME);
    }

    private static boolean hasPrincipal(Entity entity) {
        return entity != null && (!entity.principal.isEmpty() || entity.category.equals("corporate") ||
            entity.category.equals("nonprofit") || entity.category.equals("individual"));
    }

    private static boolean related(Entity a, Entity b) {
        return a != null && b != null && !a.principal.isEmpty() && a.principal.equals(b.principal);
    }

    private static Comparison result(Status status, Reason reason) {
        return new Comparison(status, reason);
    }
}
