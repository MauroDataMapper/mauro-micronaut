package org.maurodata.service.overlay

import groovy.transform.CompileStatic
import jakarta.inject.Inject
import jakarta.inject.Singleton
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.transaction.annotation.Transactional
import org.maurodata.api.overlay.OverlayApplicationDTO
import org.maurodata.api.overlay.OverlayApplicationResponseDTO
import org.maurodata.api.overlay.OverlayApplicationMatchSampleDTO
import org.maurodata.api.overlay.OverlayApplicationActionSampleDTO
import org.maurodata.api.overlay.OverlayAnnotationActionResultDTO
import org.maurodata.api.overlay.OverlayMatchRequestDTO
import org.maurodata.api.overlay.OverlayMatchResultDTO
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Model
import org.maurodata.domain.security.Role
import org.maurodata.domain.model.Path
import org.maurodata.domain.folder.Folder
import org.maurodata.domain.datamodel.DataClass
import org.maurodata.domain.datamodel.DataElement
import org.maurodata.domain.datamodel.DataModel
import org.maurodata.domain.overlay.Overlay
import org.maurodata.domain.overlay.OverlayAction
import org.maurodata.domain.overlay.OverlayActionOutcome
import org.maurodata.domain.overlay.OverlayApplicationEngine
import org.maurodata.domain.overlay.OverlayApplicationFailure
import org.maurodata.domain.overlay.OverlayApplicationPlan
import org.maurodata.domain.overlay.OverlayApplicationSample
import org.maurodata.domain.overlay.OverlayAnnotationTrace
import org.maurodata.domain.overlay.OverlayPlannedAction
import org.maurodata.domain.overlay.OverlayRule
import org.maurodata.persistence.ContentsService
import org.maurodata.persistence.cache.FacetCacheableRepository.MetadataCacheableRepository
import org.maurodata.persistence.cache.FacetCacheableRepository.AnnotationCacheableRepository
import org.maurodata.persistence.model.PathRepository
import org.maurodata.persistence.datamodel.DataClassRepository
import org.maurodata.persistence.datamodel.DataElementRepository
import org.maurodata.persistence.cache.ModelCacheableRepository.DataModelCacheableRepository
import org.maurodata.persistence.cache.ModelCacheableRepository.FolderCacheableRepository
import org.maurodata.persistence.overlay.OverlayRuleRepository
import org.maurodata.persistence.overlay.OverlayRuleTargetDTO
import org.maurodata.persistence.service.RepositoryService
import org.maurodata.visitor.GenericDomainTraversalVisitor
import org.maurodata.security.AccessControlService

import java.util.IdentityHashMap

@CompileStatic
@Singleton
class OverlayApplicationService {
    final OverlayApplicationEngine overlayApplicationEngine
    final RepositoryService repositoryService
    final ContentsService contentsService
    final PathRepository pathRepository
    final MetadataCacheableRepository metadataRepository
    final AnnotationCacheableRepository annotationRepository
    final OverlayRuleRepository overlayRuleRepository
    final AccessControlService accessControlService
    @Inject DataClassRepository dataClassRepository
    @Inject DataElementRepository dataElementRepository
    @Inject DataModelCacheableRepository dataModelRepository
    @Inject FolderCacheableRepository folderRepository

    OverlayApplicationService(OverlayApplicationEngine overlayApplicationEngine,
                              RepositoryService repositoryService, ContentsService contentsService,
                              PathRepository pathRepository, MetadataCacheableRepository metadataRepository,
                              AnnotationCacheableRepository annotationRepository, OverlayRuleRepository overlayRuleRepository,
                              AccessControlService accessControlService) {
        this.overlayApplicationEngine = overlayApplicationEngine
        this.repositoryService = repositoryService
        this.contentsService = contentsService
        this.pathRepository = pathRepository
        this.metadataRepository = metadataRepository
        this.annotationRepository = annotationRepository
        this.overlayRuleRepository = overlayRuleRepository
        this.accessControlService = accessControlService
    }

    @Transactional
    OverlayApplicationResponseDTO apply(OverlayApplicationDTO request) {
        if (!request?.rootDomainType || !request.rootId || request.overlayIds == null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, 'rootDomainType, rootId and overlayIds are required')
        }
        AdministeredItem root = repositoryService.getAdministeredItemRepository(request.rootDomainType)?.readById(request.rootId) as AdministeredItem
        if (!root) throw new HttpStatusException(HttpStatus.NOT_FOUND, 'Root item not found')
        if (!request.dryRun && root instanceof Model && root.finalised) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Cannot apply an Overlay to a finalised root')
        }
        if (request.onlyNewItemsComparedWithRootId && !(root instanceof DataModel)) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST,
                'onlyNewItemsComparedWithRootId requires a DataModel root')
        }
        pathRepository.readParentItems(root)
        root.updatePath()

        DataModel comparisonRoot = null
        List<AdministeredItem> comparisonItems = []
        if (request.onlyNewItemsComparedWithRootId) {
            comparisonRoot = dataModelRepository.loadWithContent(request.onlyNewItemsComparedWithRootId)
            if (!comparisonRoot) throw new HttpStatusException(HttpStatus.NOT_FOUND, 'Comparison DataModel not found')
            accessControlService.checkRole(Role.READER, comparisonRoot)
            comparisonRoot.setAssociations()
            pathRepository.readParentItems(comparisonRoot)
            comparisonRoot.updatePath()
            comparisonItems = collectItems(comparisonRoot)
        }

        List<Overlay> overlays = readOverlays(request.overlayIds)
        IdentityHashMap<OverlayRule, List<AdministeredItem>> indexedMatches
        List<AdministeredItem> items = []
        if (canResolveDataModelRules(overlays)) {
            indexedMatches = findDataModelRuleMatches(root, overlays)
        } else {
            contentsService.loadWithContent(root)
            pathRepository.readParentItems(root)
            root.updatePath()
            items = collectItems(root)
            indexedMatches = overlayApplicationEngine.indexSuffixMatches(items, overlays)
        }

        OverlayApplicationPlan applicationPlan
        try {
            applicationPlan = overlayApplicationEngine.plan(root, overlays, indexedMatches, items, comparisonRoot, comparisonItems)
        } catch (OverlayApplicationFailure failure) {
            throw applicationFailure(failure)
        }

        OverlayPlannedAction finalisedTarget = applicationPlan.actions.find { OverlayPlannedAction planned -> planned.item.owner?.finalised }
        if (finalisedTarget && !request.dryRun) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "Cannot apply an Overlay to an item owned by a finalised Model: ${finalisedTarget.item.path}")
        }

        try {
            overlayApplicationEngine.execute(applicationPlan, request.dryRun, accessControlService.getUser())
        } catch (OverlayApplicationFailure failure) {
            throw applicationFailure(failure)
        }
        applicationPlan.actions.each { OverlayPlannedAction planned -> persistOutcome(planned.item, planned.outcome, request.dryRun) }
        new OverlayApplicationResponseDTO(rootDomainType: root.domainType, rootId: root.id,
            overlayIds: overlays*.id, matchedActions: applicationPlan.matchedActionCount,
            appliedActions: request.dryRun ? 0 : applicationPlan.appliedCount, dryRun: request.dryRun,
            wouldApplyActions: applicationPlan.appliedCount, skippedActions: applicationPlan.matchedActionCount - applicationPlan.appliedCount,
            sampleMatch: sampleMatch(applicationPlan.sampleMatch),
            annotationActionResults: applicationPlan.annotationTraces.collect { OverlayAnnotationTrace trace -> annotationResult(trace) })
    }

    private void persistOutcome(AdministeredItem item, OverlayActionOutcome outcome, boolean dryRun) {
        if (dryRun) return
        if (outcome.itemChanged) repositoryService.getAdministeredItemRepository(item.class).update(item)
        outcome.metadataCreated.each { metadataRepository.save(it) }
        outcome.metadataUpdated.each { metadataRepository.update(it) }
        outcome.annotationsCreated.each { annotationRepository.save(it) }
        outcome.annotationsUpdated.each { annotationRepository.update(it) }
    }

    private static HttpStatusException applicationFailure(OverlayApplicationFailure failure) {
        HttpStatus status
        if (failure.kind == OverlayApplicationFailure.Kind.BAD_REQUEST) status = HttpStatus.BAD_REQUEST
        else if (failure.kind == OverlayApplicationFailure.Kind.CONFLICT) status = HttpStatus.CONFLICT
        else status = HttpStatus.UNPROCESSABLE_ENTITY
        new HttpStatusException(status, failure.message)
    }

    private static OverlayApplicationMatchSampleDTO sampleMatch(OverlayApplicationSample sample) {
        if (!sample) return null
        new OverlayApplicationMatchSampleDTO(overlayId: sample.overlay.id, overlayRuleId: sample.rule.id,
            itemDomainType: sample.item.domainType, itemId: sample.item.id, itemLabel: sample.item.label,
            itemPath: sample.item.path?.toString(), selectorPath: sample.rule.match?.path?.toString(),
            actionIds: sample.rule.actions*.id,
            actions: sample.rule.actions.collect { OverlayAction action -> sampleAction(action) })
    }

    private static OverlayAnnotationActionResultDTO annotationResult(OverlayAnnotationTrace trace) {
        new OverlayAnnotationActionResultDTO(overlayId: trace.overlay.id, overlayRuleId: trace.rule.id,
            actionId: trace.action.id, label: trace.action.label, selectorPath: trace.rule.match?.path?.toString(),
            matchedCount: trace.matchedCount, appliedCount: trace.appliedCount, wouldApplyCount: trace.wouldApplyCount,
            matchedPaths: trace.matchedPaths, matchedPathsTruncated: trace.matchedPathsTruncated)
    }

    @Transactional(readOnly = true)
    List<OverlayMatchResultDTO> matches(OverlayMatchRequestDTO request) {
        if (!request?.itemDomainType || !request.itemId) throw new HttpStatusException(HttpStatus.BAD_REQUEST, 'itemDomainType and itemId are required')
        AdministeredItem root = loadRoot(request.rootDomainType, request.rootId)
        AdministeredItem target = repositoryService.getAdministeredItemRepository(request.itemDomainType)?.readById(request.itemId) as AdministeredItem
        if (target) {
            pathRepository.readParentItems(target)
            target.updatePath()
        }
        if (!target || !target.path?.matchesRelativeTo(root.path, new Path(''), false)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'Target item is not within the supplied root')
        }
        List<Overlay> overlays = readOverlays(request.overlayIds)
        List<OverlayMatchResultDTO> result = []
        overlays.each { Overlay overlay ->
            overlay.overlayRules?.each { OverlayRule overlayRule ->
                if (overlayApplicationEngine.matchesPath(target, root, overlayRule.match)) {
                    result.add(new OverlayMatchResultDTO(overlayId: overlay.id, overlayRuleId: overlayRule.id,
                        overlayActionIds: overlayRule.actions*.id))
                }
            }
        }
        result
    }

    private AdministeredItem loadRoot(String domainType, UUID id) {
        if (!domainType || !id) throw new HttpStatusException(HttpStatus.BAD_REQUEST, 'rootDomainType and rootId are required')
        AdministeredItem root = repositoryService.getAdministeredItemRepository(domainType)?.readById(id) as AdministeredItem
        if (!root) throw new HttpStatusException(HttpStatus.NOT_FOUND, 'Root item not found')
        pathRepository.readParentItems(root)
        root.updatePath()
        root
    }

    private List<Overlay> readOverlays(List<UUID> ids) {
        if (ids == null) throw new HttpStatusException(HttpStatus.BAD_REQUEST, 'overlayIds is required')
        ids.collect { UUID id ->
            Overlay overlay = repositoryService.getModelRepository(Overlay)?.readById(id) as Overlay
            if (!overlay) throw new HttpStatusException(HttpStatus.NOT_FOUND, "Overlay not found: $id")
            overlay.overlayRules = overlayRuleRepository.findAllByOverlayIdOrderByOrderAsc(id)
            overlay
        }
    }

    private static boolean canResolveDataModelRules(List<Overlay> overlays) {
        for (Overlay overlay : overlays) {
            if (overlay.overlayRules == null) continue
            for (OverlayRule rule : overlay.overlayRules) {
                List<Path.PathNode> nodes = rule.match?.path?.nodes ?: []
                if (nodes.isEmpty()) continue
                if (!nodes[0].prefix?.equalsIgnoreCase('dc')) return false
                if (nodes.size() == 1) continue
                if (nodes.size() != 2 || !nodes[1].prefix?.equalsIgnoreCase('de')) return false
            }
        }
        true
    }

    /**
     * Resolve DataClass and DataElement selectors in SQL and hydrate only the resulting items.
     * The path matcher still verifies root scoping and the complete selector against each
     * candidate, including model identifiers and whole-path suffix behavior.
     */
    private IdentityHashMap<OverlayRule, List<AdministeredItem>> findDataModelRuleMatches(
        AdministeredItem root, List<Overlay> overlays) {
        IdentityHashMap<OverlayRule, List<AdministeredItem>> matches = new IdentityHashMap<>()
        Map<UUID, OverlayRule> ruleById = [:]
        overlays.each { Overlay overlay ->
            overlay.overlayRules?.each { OverlayRule rule ->
                matches.put(rule, [])
                ruleById.put(rule.id, rule)
                if (!rule.match?.path?.nodes) {
                    if (overlayApplicationEngine.matchesPath(root, root, rule.match)) matches.get(rule).add(root)
                }
            }
        }
        List<UUID> modelIds = modelIdsWithin(root)
        if (!modelIds) return matches
        List<OverlayRuleTargetDTO> targets = overlayRuleRepository.findDataModelRuleTargets(overlays*.id, modelIds)
        Set<UUID> dataClassIds = targets.findAll { OverlayRuleTargetDTO target -> target.itemDomainType == 'DataClass' }*.itemId as Set<UUID>
        Set<UUID> dataElementIds = targets.findAll { OverlayRuleTargetDTO target -> target.itemDomainType == 'DataElement' }*.itemId as Set<UUID>
        Map<UUID, AdministeredItem> itemsById = [:]
        if (dataClassIds) {
            dataClassRepository.findAllByIdIn(dataClassIds).each { DataClass item -> itemsById.put(item.id, item) }
        }
        if (dataElementIds) {
            dataElementRepository.findAllByIdIn(dataElementIds).each { DataElement item -> itemsById.put(item.id, item) }
        }
        itemsById.values().each { AdministeredItem item ->
            pathRepository.readParentItems(item)
            item.updatePath()
        }
        targets.each { OverlayRuleTargetDTO target ->
            OverlayRule rule = ruleById[target.overlayRuleId]
            AdministeredItem item = itemsById[target.itemId]
            if (rule && item && overlayApplicationEngine.matchesPath(item, root, rule.match)) matches.get(rule).add(item)
        }
        matches
    }

    private List<UUID> modelIdsWithin(AdministeredItem root) {
        if (root instanceof DataModel) return [root.id]
        if (!(root instanceof Folder)) {
            Model owner = root.owner
            if (owner instanceof DataModel) return [owner.id]
        }
        if (!(root instanceof Folder)) return []

        Set<UUID> folderIds = [root.id] as Set<UUID>
        Set<UUID> frontier = [root.id] as Set<UUID>
        while (frontier) {
            List<Folder> children = folderRepository.readAllByFolderIdIn(frontier)
            frontier = children*.id.findAll { UUID id -> folderIds.add(id) } as Set<UUID>
        }
        dataModelRepository.readAllByFolderIdIn(folderIds)*.id as List<UUID>
    }

    private static List<AdministeredItem> collectItems(AdministeredItem root) {
        List<AdministeredItem> items = []
        GenericDomainTraversalVisitor visitor = new GenericDomainTraversalVisitor()
        visitor.onEnter(AdministeredItem, { AdministeredItem item ->
            item.updatePath()
            items.add(item)
        })
        root.accept(visitor)
        items
    }


    private static OverlayApplicationActionSampleDTO sampleAction(OverlayAction action) {
        String value = action.value?.toString() ?: ''
        int previewLength = Math.min(value.length(), 240)
        String description = action.description ?: ''
        int descriptionPreviewLength = Math.min(description.length(), 240)
        new OverlayApplicationActionSampleDTO(id: action.id, type: action.type, field: action.field,
            namespace: action.namespace, key: action.key, label: action.label, policy: action.policy, source: action.source,
            valuePreview: value.substring(0, previewLength), valueTruncated: value.length() > previewLength,
            descriptionPreview: description.substring(0, descriptionPreviewLength),
            descriptionTruncated: description.length() > descriptionPreviewLength)
    }

}
