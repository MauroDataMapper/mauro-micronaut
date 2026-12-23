package org.maurodata.domain.overlay

import groovy.transform.CompileStatic
import jakarta.inject.Singleton
import org.maurodata.domain.facet.Annotation
import org.maurodata.domain.facet.Metadata
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Model
import org.maurodata.domain.model.ModelPathMatch
import org.maurodata.domain.model.Path
import org.maurodata.domain.security.CatalogueUser

import java.util.IdentityHashMap

@CompileStatic
@Singleton
class OverlayApplicationEngine {
    static final String NAMESPACE = 'org.maurodata.overlay'
    static final String SOURCES_KEY = 'source'
    static final int MAX_ANNOTATION_MATCHED_PATHS = 50
    private static final Set<String> WRITABLE_VALUE_FIELDS = ['description', 'minMultiplicity', 'maxMultiplicity'] as Set<String>

    static boolean matchesPath(AdministeredItem item, AdministeredItem root, ModelPathMatch match) {
        item.path?.matchesRelativeTo(root.path, match?.path, true, match?.matchPathSuffix ?: false,
            match?.matchFirstNodeIdentifierSuffix ?: false)
    }

    static IdentityHashMap<OverlayRule, List<AdministeredItem>> indexSuffixMatches(
        List<AdministeredItem> items, List<Overlay> overlays) {
        IdentityHashMap<OverlayRule, List<AdministeredItem>> matchesByRule = new IdentityHashMap<>()
        SuffixMatchNode trie = new SuffixMatchNode()
        overlays.each { Overlay overlay ->
            overlay.overlayRules?.each { OverlayRule rule ->
                List<Path.PathNode> selector = rule.match?.path?.nodes
                if (!rule.match?.matchPathSuffix || !selector || !selector[0].prefix?.equalsIgnoreCase('dc') ||
                    !rule.match?.matchFirstNodeIdentifierSuffix || selector.size() > 2 ||
                    (selector.size() == 2 && !selector[1].prefix?.equalsIgnoreCase('de'))) return

                matchesByRule.put(rule, [])
                SuffixMatchNode node = trie
                String tableSuffix = selector[0].identifier
                for (int i = tableSuffix.length() - 1; i >= 0; i--) {
                    Character character = tableSuffix.charAt(i)
                    if (!node.children.containsKey(character)) node.children.put(character, new SuffixMatchNode())
                    node = node.children.get(character)
                }
                if (selector.size() == 1) {
                    node.tableRules.add(rule)
                } else {
                    String elementIdentifier = selector[1].identifier
                    if (!node.elementRules.containsKey(elementIdentifier)) node.elementRules.put(elementIdentifier, [])
                    node.elementRules.get(elementIdentifier).add(rule)
                }
            }
        }
        if (matchesByRule.isEmpty()) return matchesByRule

        items.each { AdministeredItem item ->
            List<Path.PathNode> pathNodes = item.path?.nodes
            if (!pathNodes) return
            Path.PathNode terminal = pathNodes.last()
            boolean isDataElement = terminal.prefix?.equalsIgnoreCase('de')
            boolean isDataClass = terminal.prefix?.equalsIgnoreCase('dc')
            if (!isDataElement && !isDataClass) return
            if (isDataElement && pathNodes.size() < 2) return

            String tableIdentifier = isDataClass ? terminal.identifier : pathNodes[pathNodes.size() - 2].identifier
            if (isDataElement && !pathNodes[pathNodes.size() - 2].prefix?.equalsIgnoreCase('dc')) return
            SuffixMatchNode node = trie
            collectSuffixMatches(node, item, isDataElement ? terminal.identifier : null, matchesByRule)
            for (int i = tableIdentifier.length() - 1; i >= 0; i--) {
                node = node.children.get(tableIdentifier.charAt(i))
                if (node == null) break
                collectSuffixMatches(node, item, isDataElement ? terminal.identifier : null, matchesByRule)
            }
        }
        matchesByRule
    }

    private static void collectSuffixMatches(SuffixMatchNode node, AdministeredItem item, String elementIdentifier,
                                             IdentityHashMap<OverlayRule, List<AdministeredItem>> matchesByRule) {
        if (elementIdentifier == null) {
            node.tableRules.each { OverlayRule rule -> matchesByRule.get(rule).add(item) }
        } else {
            node.elementRules.get(elementIdentifier)?.each { OverlayRule rule -> matchesByRule.get(rule).add(item) }
        }
    }

    static UUID nearestModelId(AdministeredItem item, AdministeredItem root) {
        AdministeredItem current = item
        while (current && current != root) {
            if (current instanceof Model) return current.id
            current = current.parent
        }
        root instanceof Model ? root.id : null
    }

    private static boolean sameItemIdentity(AdministeredItem item, AdministeredItem root,
                                            AdministeredItem previousItem, AdministeredItem previousRoot) {
        if (item.domainType != previousItem.domainType) return false
        List<Path.PathNode> itemPath = item.path?.nodes
        List<Path.PathNode> rootPath = root.path?.nodes
        List<Path.PathNode> previousItemPath = previousItem.path?.nodes
        List<Path.PathNode> previousRootPath = previousRoot.path?.nodes
        if (itemPath == null || rootPath == null || previousItemPath == null || previousRootPath == null ||
            itemPath.size() < rootPath.size() || previousItemPath.size() < previousRootPath.size()) return false
        List<String> relativePath = itemPath.drop(rootPath.size()).collect { Path.PathNode node -> node.toString() }
        List<String> previousRelativePath = previousItemPath.drop(previousRootPath.size())
            .collect { Path.PathNode node -> node.toString() }
        relativePath == previousRelativePath
    }

    static OverlayApplicationPlan plan(AdministeredItem root, List<Overlay> overlays,
                                       IdentityHashMap<OverlayRule, List<AdministeredItem>> indexedMatches,
                                       List<AdministeredItem> items, AdministeredItem comparisonRoot = null,
                                       List<AdministeredItem> comparisonItems = []) {
        OverlayApplicationPlan plan = new OverlayApplicationPlan()
        IdentityHashMap<OverlayAction, OverlayAnnotationTrace> tracesByAction = new IdentityHashMap<>()
        overlays.each { Overlay overlay ->
            overlay.overlayRules?.each { OverlayRule rule ->
                List<AdministeredItem> matches = indexedMatches.containsKey(rule) ? indexedMatches.get(rule) :
                    items.findAll { AdministeredItem item -> matchesPath(item, root, rule.match) }
                if (matches.size() > 1 && !(rule.match?.allowMultipleModels)) {
                    Set<UUID> matchingModels = matches.collect { AdministeredItem item -> nearestModelId(item, root) }
                        .findAll { UUID id -> id != null } as Set<UUID>
                    if (matchingModels.size() > 1) {
                        throw failure(OverlayApplicationFailure.Kind.CONFLICT,
                            "Overlay [$overlay.label] OverlayRule is ambiguous across Models; specify modelIdentifier or allowMultipleModels")
                    }
                }
                rule.actions?.each { OverlayAction action ->
                    if ((action.type ?: '').equalsIgnoreCase('annotation') && !tracesByAction.containsKey(action)) {
                        OverlayAnnotationTrace trace = new OverlayAnnotationTrace(overlay: overlay, rule: rule, action: action)
                        tracesByAction.put(action, trace)
                        plan.annotationTraces.add(trace)
                    }
                }
                if (plan.sampleMatch == null && matches) {
                    plan.sampleMatch = new OverlayApplicationSample(overlay: overlay, rule: rule, item: matches.first())
                }
                matches.each { AdministeredItem item -> rule.actions?.each { OverlayAction action ->
                    plan.matchedActionCount++
                    String pathAttribute = rule.match?.path?.attribute
                    if (pathAttribute && action.field && normalizeField(action.field) != pathAttribute) {
                        throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST,
                            'Overlay match attribute and action field must agree')
                    }
                    OverlayAnnotationTrace trace = tracesByAction.get(action)
                    if (trace) {
                        trace.matchedCount++
                        if (trace.matchedPaths.size() < MAX_ANNOTATION_MATCHED_PATHS) trace.matchedPaths.add(item.path?.toString())
                        else trace.matchedPathsTruncated = true
                    }
                    if (comparisonRoot && comparisonItems.any { AdministeredItem oldItem ->
                        sameItemIdentity(item, root, oldItem, comparisonRoot)
                    }) return
                    plan.actions.add(new OverlayPlannedAction(overlay: overlay, rule: rule, item: item,
                        action: action, field: action.field ?: pathAttribute, annotationTrace: trace))
                } }
            }
        }
        plan
    }

    static void execute(OverlayApplicationPlan plan, boolean dryRun, CatalogueUser catalogueUser = null) {
        plan.actions.each { OverlayPlannedAction planned ->
            planned.outcome = applyAction(planned.item, planned.action, planned.field, dryRun, catalogueUser)
            if (planned.outcome.accepted) {
                plan.appliedCount++
                if (planned.annotationTrace) {
                    if (dryRun) planned.annotationTrace.wouldApplyCount++
                    else planned.annotationTrace.appliedCount++
                }
            }
        }
    }

    static OverlayActionOutcome applyAction(AdministeredItem item, OverlayAction action, String requestedField,
                                            boolean dryRun = false, CatalogueUser catalogueUser = null) {
        OverlayActionOutcome outcome = new OverlayActionOutcome()
        if (!action) return outcome
        if ((action.type ?: '').equalsIgnoreCase('annotation')) {
            return applyAnnotationAction(item, action, dryRun, catalogueUser)
        }
        if (isEmptyValue(action.value)) return outcome
        OverlayActionPolicy policy = policy(action.policy)

        if ((action.type ?: '').equalsIgnoreCase('value')) {
            String field = normalizeField(requestedField)
            Class propertyType = writableScalarPropertyType(item, field)
            Object before = item[field]
            boolean accepted = policy == OverlayActionPolicy.ALWAYS ||
                (policy == OverlayActionPolicy.OVERWRITE_IF_EMPTY && isEmptyValue(before))
            if (policy == OverlayActionPolicy.ADD) {
                throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST,
                    'Add policy is only supported for metadata values')
            }
            Object convertedValue = accepted ? convertValue(action.value, propertyType, field) : null
            if (accepted && !dryRun) {
                item[field] = convertedValue
                outcome.itemChanged = true
            }
            outcome.accepted = accepted
        } else if ((action.type ?: '').equalsIgnoreCase('metadata')) {
            if (!action.namespace || !action.key) {
                throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, 'Metadata actions require namespace and key')
            }
            String incoming = scalarString(action.value)
            Metadata facet = item.metadata?.find { Metadata current -> current.namespace == action.namespace && current.key == action.key }
            String before = facet?.value
            String result
            if (policy == OverlayActionPolicy.ALWAYS) result = incoming
            else if (policy == OverlayActionPolicy.OVERWRITE_IF_EMPTY) result = isEmptyValue(before) ? incoming : before
            else result = mergeCsv(before, incoming)
            outcome.accepted = policy == OverlayActionPolicy.ALWAYS || policy == OverlayActionPolicy.ADD || isEmptyValue(before)
            if (outcome.accepted && !dryRun) {
                if (!facet) {
                    facet = new Metadata(id: UUID.randomUUID(), namespace: action.namespace, key: action.key, value: result,
                        multiFacetAwareItem: item, multiFacetAwareItemId: item.id, multiFacetAwareItemDomainType: item.domainType)
                    item.metadata.add(facet)
                    outcome.metadataCreated.add(facet)
                } else {
                    facet.value = result
                    outcome.metadataUpdated.add(facet)
                }
            }
        } else {
            throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, "Unsupported Overlay action type: $action.type")
        }
        if (outcome.accepted && !dryRun) {
            addSource(item, action.source, outcome)
        }
        outcome
    }

    static String normalizeField(String field) {
        field?.startsWith('@') ? field.substring(1) : field
    }

    static boolean isEmptyValue(Object value) {
        if (value == null) return true
        if (value instanceof CharSequence) return value.toString().trim().length() == 0
        if (value instanceof Collection) return ((Collection) value).isEmpty()
        if (value instanceof Map) return ((Map) value).isEmpty()
        false
    }

    private static OverlayActionOutcome applyAnnotationAction(AdministeredItem item, OverlayAction action,
                                                               boolean dryRun, CatalogueUser catalogueUser) {
        if (!action.label?.trim()) throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, 'Annotation actions require a label')
        if (action.description == null) throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, 'Annotation actions require a description')
        OverlayActionPolicy policy = policy(action.policy)
        if (policy == OverlayActionPolicy.ADD) {
            throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, 'Add policy is only supported for metadata values')
        }
        Annotation annotation = item.annotations?.find { Annotation current -> current.label == action.label }
        OverlayActionOutcome outcome = new OverlayActionOutcome(
            accepted: policy == OverlayActionPolicy.ALWAYS || isEmptyValue(annotation?.description))
        if (outcome.accepted && !dryRun) {
            if (!annotation) {
                annotation = new Annotation(label: action.label, description: action.description,
                    multiFacetAwareItem: item, multiFacetAwareItemId: item.id,
                    multiFacetAwareItemDomainType: item.domainType, catalogueUser: catalogueUser)
                item.annotations.add(annotation)
                outcome.annotationsCreated.add(annotation)
            } else {
                annotation.description = action.description
                outcome.annotationsUpdated.add(annotation)
            }
            addSource(item, action.source, outcome)
        }
        outcome
    }

    private static OverlayActionPolicy policy(String identifier) {
        try {
            OverlayActionPolicy.fromIdentifier(identifier ?: OverlayActionPolicy.ALWAYS.identifier)
        } catch (IllegalArgumentException exception) {
            throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, exception.message)
        }
    }

    private static Class writableScalarPropertyType(AdministeredItem item, String field) {
        if (!field) throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, 'Overlay value actions require a field or path attribute')
        if (!WRITABLE_VALUE_FIELDS.contains(field)) {
            throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, "Unsupported Overlay value field: $field")
        }
        def property = item.hasProperty(field)
        if (!property?.properties?.setter) throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, "Unsupported Overlay value field: $field")
        Class propertyType = property.type
        if (Collection.isAssignableFrom(propertyType) || Map.isAssignableFrom(propertyType) || propertyType.isArray() ||
            !(CharSequence.isAssignableFrom(propertyType) || propertyType == Boolean || Number.isAssignableFrom(propertyType) || propertyType.isEnum())) {
            throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, "Overlay value field must be a writable scalar property: $field")
        }
        propertyType
    }

    private static Object convertValue(Object value, Class type, String field) {
        if (type.isInstance(value)) return value
        String text = scalarString(value)
        try {
            if (type == String || CharSequence.isAssignableFrom(type)) return text
            if (type == Boolean || type == boolean) {
                if (!text.equalsIgnoreCase('true') && !text.equalsIgnoreCase('false')) throw new IllegalArgumentException()
                return Boolean.valueOf(text)
            }
            if (Number.isAssignableFrom(type)) {
                BigDecimal number = new BigDecimal(text)
                if (type == Integer || type == int) return number.intValueExact()
                if (type == Long || type == long) return number.longValueExact()
                if (type == Short || type == short) return number.shortValueExact()
                if (type == Byte || type == byte) return number.byteValueExact()
                if (type == Float || type == float) return number.floatValue()
                if (type == Double || type == double) return number.doubleValue()
                if (type == BigDecimal) return number
            }
            if (type.isEnum()) {
                for (Object enumConstant : type.enumConstants) {
                    Enum enumValue = (Enum) enumConstant
                    if (enumValue.name() == text) return enumValue
                }
                throw new IllegalArgumentException("Unknown enum value: $text")
            }
        } catch (Exception ignored) {
            throw failure(OverlayApplicationFailure.Kind.UNPROCESSABLE_ENTITY, "Value cannot be converted for Overlay field: $field")
        }
        throw failure(OverlayApplicationFailure.Kind.UNPROCESSABLE_ENTITY, "Value cannot be converted for Overlay field: $field")
    }

    private static String scalarString(Object value) {
        if (value instanceof Collection || value instanceof Map || value.getClass().isArray()) {
            throw failure(OverlayApplicationFailure.Kind.BAD_REQUEST, 'Overlay values must be scalar')
        }
        String.valueOf(value)
    }

    private static void addSource(AdministeredItem item, String source, OverlayActionOutcome outcome) {
        if (!source?.trim()) return
        Metadata sources = item.metadata.find { Metadata current -> current.namespace == NAMESPACE && current.key == SOURCES_KEY }
        List<String> values = parseCsv(sources?.value)
        if (!values.contains(source)) values.add(source)
        String value = encodeCsv(values)
        if (!sources) {
            sources = new Metadata(id: UUID.randomUUID(), namespace: NAMESPACE, key: SOURCES_KEY, value: value,
                multiFacetAwareItem: item, multiFacetAwareItemId: item.id, multiFacetAwareItemDomainType: item.domainType)
            item.metadata.add(sources)
            outcome.metadataCreated.add(sources)
        } else {
            sources.value = value
            outcome.metadataUpdated.add(sources)
        }
    }

    private static String mergeCsv(String current, String incoming) {
        List<String> merged = parseCsv(current)
        parseCsv(incoming).each { String value -> if (!merged.contains(value)) merged.add(value) }
        encodeCsv(merged)
    }

    private static List<String> parseCsv(String text) {
        List<String> fields = []
        if (text == null || text.isEmpty()) return fields
        StringBuilder field = new StringBuilder()
        boolean quoted = false
        char quote = '"'.charAt(0)
        char separator = ','.charAt(0)
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i)
            if (ch == quote) {
                if (quoted && i + 1 < text.length() && text.charAt(i + 1) == quote) { field.append(quote); i++ }
                else quoted = !quoted
            } else if (ch == separator && !quoted) { fields.add(field.toString()); field.setLength(0) }
            else field.append(ch)
        }
        fields.add(field.toString())
        fields
    }

    private static String encodeCsv(List<String> fields) {
        fields.collect { String value ->
            value.contains(',') || value.contains('"') || value.contains('\n') ? '"' + value.replace('"', '""') + '"' : value
        }.join(',')
    }

    private static OverlayApplicationFailure failure(OverlayApplicationFailure.Kind kind, String message) {
        new OverlayApplicationFailure(kind, message)
    }

    private static class SuffixMatchNode {
        Map<Character, SuffixMatchNode> children = [:]
        List<OverlayRule> tableRules = []
        Map<String, List<OverlayRule>> elementRules = [:]
    }
}
