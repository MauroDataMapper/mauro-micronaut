package org.maurodata.service.path

import org.maurodata.api.facet.DataFlowSourceCreateDTO

import groovy.transform.CompileStatic
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Model
import org.maurodata.domain.model.Path
import org.maurodata.domain.facet.ItemLink
import org.maurodata.domain.datamodel.DataClass
import org.maurodata.domain.datamodel.DataElement
import org.maurodata.domain.datamodel.DataComponent
import org.maurodata.domain.datamodel.DataComponentItem
import org.maurodata.domain.datamodel.DataModel
import org.maurodata.api.facet.DataComponentCreateDTO
import org.maurodata.api.facet.DataComponentItemCreateDTO
import org.maurodata.persistence.ContentsService
import org.maurodata.persistence.cache.AdministeredItemCacheableRepository
import org.maurodata.persistence.cache.FacetCacheableRepository
import org.maurodata.persistence.cache.ModelCacheableRepository
import org.maurodata.persistence.model.PathRepository
import org.maurodata.domain.security.Role
import org.maurodata.security.AccessControlService
import io.micronaut.transaction.annotation.Transactional

@CompileStatic
@Singleton
class DataFlowNetworkService {
    private static final String DATA_FLOW_LINK_TYPE = DataComponent.DATA_FLOW_TYPE
    private static final Set<String> DATA_FLOW_ENDPOINT_TYPES = ['DataClass', 'DataElement', 'DataComponent'] as Set<String>
    private static final Set<String> DATA_FLOW_PRODUCED_TARGET_TYPES = ['DataClass', 'DataElement'] as Set<String>

    @Inject PathRepository pathRepository
    @Inject AccessControlService accessControlService
    @Inject VisiblePathModelResolver visiblePathModelResolver
    @Inject FacetCacheableRepository.ItemLinkCacheableRepository itemLinkRepository
    @Inject AdministeredItemCacheableRepository.DataComponentCacheableRepository dataComponentRepository
    @Inject AdministeredItemCacheableRepository.DataComponentItemCacheableRepository dataComponentItemRepository
    @Inject AdministeredItemCacheableRepository.DataClassCacheableRepository dataClassRepository
    @Inject AdministeredItemCacheableRepository.DataElementCacheableRepository dataElementRepository
    @Inject ModelCacheableRepository.DataModelCacheableRepository dataModelRepository
    @Inject PathPrefixTypeLookup pathPrefixTypeLookup
    @Inject ContentsService contentsService
    @Inject DataComponentRefinementService componentRefinementService

    List<ItemLink> list(AdministeredItem target) {
        itemLinkRepository.readAllByMultiFacetAwareItemIdAndType(target.id, DATA_FLOW_LINK_TYPE) as List<ItemLink>
    }

    // ItemLinks are stored on the target item; each Path identifies the source item.
    ItemLink create(AdministeredItem target, String pathString) {
        create(target, pathString, [:])
    }

    ItemLink create(AdministeredItem target, String pathString, Map<String, String> metadata) {
        Path path = normaliseAndValidate(pathString, target)
        if (list(target).any { ItemLink itemLink -> itemLink.path?.toString() == path.toString() }) {
            throw new HttpStatusException(HttpStatus.CONFLICT, 'This data flow path already exists on the item')
        }
        itemLinkRepository.save(new ItemLink(type: DATA_FLOW_LINK_TYPE, path: path, metadata: metadata ?: [:]).tap {
            multiFacetAwareItem = target
            multiFacetAwareItemId = target.id
            multiFacetAwareItemDomainType = target.domainType
            updateCreationProperties()
            catalogueUser = accessControlService.getUser()
        })
    }

    List<DataComponent> listDataFlowNetworkComponents(UUID dataModelId) {
        DataModel dataModel = dataModelRepository.readById(dataModelId)
        if (!dataModel) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataModel not found')
        }
        accessControlService.checkRole(Role.READER, dataModel)
        List<DataComponent> components = (dataComponentRepository.readAllByDataModel(dataModel) ?: [])
            .findAll { DataComponent component -> component.type == DataComponent.DATA_FLOW_TYPE }
        components.each { DataComponent component ->
            pathRepository.readParentItems(component)
            component.updatePath()
            component.updateBreadcrumbs()
            component.dataComponentItems = dataComponentItemRepository.readAllByDataComponent(component) ?: []
        }
        components
    }

    @Transactional
    DataComponent createDataFlowNetworkComponent(UUID dataModelId, DataComponentCreateDTO request) {
        DataModel dataModel = dataModelRepository.readById(dataModelId)
        if (!dataModel) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataModel not found')
        }
        accessControlService.checkRole(Role.EDITOR, dataModel)
        if (!request?.label?.trim()) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'A DataFlow component label is required')
        }

        pathRepository.readParentItems(dataModel)
        dataModel.updatePath()
        Model owningModel = dataModel.owner
        if (!owningModel || owningModel.finalised) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The DataModel must have an editable version-owning Model')
        }

        DataComponent candidate = new DataComponent(type: DataComponent.DATA_FLOW_TYPE, label: request.label.trim())
        if (dataComponentRepository.findAllByParentAndPathIdentifier(dataModel.id, candidate.pathIdentifier)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, 'A DataFlow component with this type and label already exists in the DataModel')
        }

        DataComponent component = dataComponentRepository.save(candidate.tap {
            parent = dataModel
            updateCreationProperties()
            catalogueUser = accessControlService.getUser()
        })
        pathRepository.readParentItems(component)
        component.updatePath()

        (request.items ?: [] as List<DataComponentItemCreateDTO>).each { DataComponentItemCreateDTO itemRequest ->
            if (!itemRequest?.label?.trim() || !itemRequest.kind?.trim()) {
                throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    'Each DataComponentItem requires a label and kind')
            }
            DataComponentItem item = new DataComponentItem(
                label: itemRequest.label.trim(), description: itemRequest.description,
                kind: itemRequest.kind.trim(), dataType: itemRequest.dataType, value: itemRequest.value).tap {
                parent = component
                updateCreationProperties()
                catalogueUser = accessControlService.getUser()
            }
            dataComponentItemRepository.save(item)
            item.updatePath()
            component.dataComponentItems << item
        }

        if (request.refinesComponentPath?.trim()) {
            componentRefinementService.create(dataModelId, component.id, request.refinesComponentPath)
        }

        (request.consumes ?: [] as List<DataFlowSourceCreateDTO>).each { DataFlowSourceCreateDTO consume ->
            if (!consume?.path?.trim()) {
                throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Each consumes entry requires a path')
            }
            create(component, consume.path, consume.metadata)
        }

        (request.produces ?: [] as List<DataFlowSourceCreateDTO>).each { DataFlowSourceCreateDTO produce ->
            AdministeredItem producedTarget = resolveProducedTarget(dataModel, produce?.path)
            accessControlService.checkRole(Role.EDITOR, producedTarget)
            create(producedTarget, component.path.localPath().toString(), produce.metadata)
        }
        component
    }

    DataComponent showDataFlowNetworkComponent(UUID dataModelId, UUID id) {
        DataModel dataModel = dataModelRepository.readById(dataModelId)
        if (!dataModel) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataModel not found')
        }
        DataComponent component = dataComponentRepository.readById(id)
        ensureComponentOwner(component, dataModel)
        accessControlService.checkRole(Role.READER, component)
        pathRepository.readParentItems(component)
        component.updatePath()
        component.dataComponentItems = dataComponentItemRepository.readAllByDataComponent(component) ?: []
        component
    }

    @Transactional
    boolean deleteDataFlowNetworkComponent(UUID dataModelId, UUID id) {
        DataModel dataModel = dataModelRepository.readById(dataModelId)
        if (!dataModel) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataModel not found')
        }
        DataComponent component = dataComponentRepository.loadWithContent(id)
        ensureComponentOwner(component, dataModel)
        pathRepository.readParentItems(component)
        component.updatePath()
        accessControlService.checkRole(Role.EDITOR, component)
        ensureTargetModelEditable(component)
        deleteLocalTargetLinksWithComponentAsSource(dataModel, component)
        contentsService.deleteWithContent(component)
    }

    ItemLink show(AdministeredItem target, UUID id) {
        ItemLink itemLink = itemLinkRepository.readById(id)
        ensureOwner(itemLink, target)
        itemLink
    }

    boolean delete(AdministeredItem target, UUID id) {
        ItemLink itemLink = itemLinkRepository.readById(id)
        ensureOwner(itemLink, target)
        ensureTargetModelEditable(target)
        itemLinkRepository.delete(itemLink) > 0
    }

    Path normaliseAndValidate(String pathString, AdministeredItem target) {
        if (pathString == null || pathString.trim().isEmpty()) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'A data flow path is required')
        }

        Path path
        try {
            path = Path.fromPathRootedAtFirstModelIdentifier(pathString)
        } catch (IllegalArgumentException e) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid data flow path: ${e.message}")
        }
        boolean absolute = path.isAbsolute()

        Model owningModel = ensureTargetModelEditable(target)
        Path.PathNode targetRoot = owningModel.path?.modelRootNode

        if (absolute && targetRoot && path.modelRootNode.isSameModelRoot(targetRoot)) {
            path = new Path(path.nodes.drop(1))
        } else if (absolute) {
            validateAbsoluteRoot(path.nodes[0])
        }

        if (!path.nodes) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'A data flow path must identify a source path')
        }

        String sourceDomainType = pathPrefixTypeLookup.getDomainType(path.lastPathNode()?.prefix)
        if (!DATA_FLOW_ENDPOINT_TYPES.contains(sourceDomainType)) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'DataFlow sources must be DataClasses, DataElements or DataFlow components')
        }
        if (!DATA_FLOW_ENDPOINT_TYPES.contains(target.domainType)) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'DataFlow targets must be DataClasses, DataElements or DataFlow components')
        }
        if (target instanceof DataComponent && target.type != DataComponent.DATA_FLOW_TYPE) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The DataComponent target must have type DataFlow')
        }
        if (target instanceof DataComponent && sourceDomainType == 'DataComponent') {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'DataFlow links cannot connect two DataComponents')
        }
        if (!(target instanceof DataComponent) && sourceDomainType != 'DataComponent') {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'A DataFlow link must have a DataFlow component at one end')
        }

        // Reject direct self-lineage when the relative or absolute path currently resolves.
        AdministeredItem resolved = resolveFromModel(owningModel, path, !absolute)
        if (resolved && !(resolved instanceof DataClass || resolved instanceof DataElement || resolved instanceof DataComponent)) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'DataFlow sources must be DataClasses, DataElements or DataFlow components')
        }
        if (resolved instanceof DataComponent) {
            if (resolved.type != DataComponent.DATA_FLOW_TYPE) {
                throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The DataComponent source must have type DataFlow')
            }
        }
        if (resolved?.id == target.id && resolved.domainType == target.domainType) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'An item cannot be a source of its own lineage')
        }
        path
    }

    private AdministeredItem resolveProducedTarget(DataModel dataModel, String pathString) {
        if (!pathString?.trim()) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Each produces entry requires a relative target path')
        }
        Path relativePath
        try {
            relativePath = Path.fromPathRootedAtFirstModelIdentifier(pathString)
        } catch (IllegalArgumentException e) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid produces path: ${e.message}")
        }
        if (relativePath.isAbsolute() || !relativePath.nodes) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Produces paths must be relative to the component DataModel')
        }
        String targetDomainType = pathPrefixTypeLookup.getDomainType(relativePath.lastPathNode()?.prefix)
        if (!DATA_FLOW_PRODUCED_TARGET_TYPES.contains(targetDomainType)) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'DataFlow produced targets must be DataClasses or DataElements')
        }
        pathRepository.readParentItems(dataModel)
        dataModel.updatePath()
        Path basePath = dataModel.path
        Path.PathNode dataModelNode = basePath?.lastPathNode()
        if (!dataModelNode) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The DataModel has no path')
        }
        Path fullPath = new Path(([dataModelNode] + relativePath.nodes) as List<Path.PathNode>)
        AdministeredItem resolved = pathRepository.findResourcesByPathFromRootResource(dataModel, fullPath)
        if (!resolved) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'A produces target path did not resolve in the component DataModel')
        }
        pathRepository.readParentItems(resolved)
        if (owningDataModel(resolved)?.id != dataModel.id) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'Produces targets must belong to the component DataModel')
        }
        resolved
    }

    private void deleteLocalTargetLinksWithComponentAsSource(DataModel dataModel, DataComponent component) {
        List<UUID> targetIds = []
        (dataClassRepository.readAllByDataModel(dataModel) ?: [] as List<DataClass>).each { DataClass dataClass ->
            targetIds.add(dataClass.id)
        }
        (dataElementRepository.readAllByDataClassDataModelIdIn([dataModel.id]) ?: [] as List<DataElement>).each { DataElement dataElement ->
            targetIds.add(dataElement.id)
        }
        if (!targetIds) {
            return
        }

        Set<String> componentSourcePaths = [component.path.localPath().toString(), component.path.toString()] as Set<String>
        itemLinkRepository.readAllByMultiFacetAwareItemIdInAndType(targetIds.unique(), DATA_FLOW_LINK_TYPE)
            .findAll { ItemLink itemLink -> itemLink.path?.toString() in componentSourcePaths }
            .each { ItemLink itemLink -> itemLinkRepository.delete(itemLink) }
    }

    private static DataModel owningDataModel(AdministeredItem item) {
        if (item instanceof DataClass) {
            return ((DataClass) item).dataModel
        }
        if (item instanceof DataElement) {
            return ((DataElement) item).dataModel
        }
        if (item instanceof DataComponent) {
            return ((DataComponent) item).dataModel
        }
        null
    }

    private static void ensureComponentOwner(DataComponent component, DataModel dataModel) {
        if (!component || component.type != DataComponent.DATA_FLOW_TYPE || component.dataModel?.id != dataModel.id) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataComponent not found in the supplied DataModel')
        }
    }

    private void validateAbsoluteRoot(Path.PathNode root) {
        PathModelCandidates candidates = visiblePathModelResolver.findVisibleModelCandidatesForPathRoot(root)
        if (candidates.draftModels) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'An absolute data flow path cannot identify an unfinalised Model')
        }
        if (candidates.finalisedModels.size() > 1) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The absolute data flow path identifies more than one visible finalised Model')
        }
        // A path to a missing source is allowed; if a matching Model is visible, it must be finalised.
    }

    private AdministeredItem resolveFromModel(Model model, Path path, boolean relative) {
        Path resolvedPath = path
        if (relative) {
            pathRepository.readParentItems(model)
            model.updatePath()
            Path.PathNode root = model.path?.modelRootNode
            if (!root) {
                return null
            }
            resolvedPath = new Path(([root] + path.nodes) as List<Path.PathNode>)
        } else {
            PathModelCandidates candidates = visiblePathModelResolver.findVisibleModelCandidatesForPathRoot(path.nodes[0])
            if (candidates.finalisedModels.size() != 1) {
                return null
            }
            model = candidates.finalisedModels[0]
        }
        pathRepository.findResourcesByPathFromRootResource(model, resolvedPath)
    }

    private static void ensureOwner(ItemLink itemLink, AdministeredItem target) {
        if (!itemLink || itemLink.type != DATA_FLOW_LINK_TYPE || itemLink.multiFacetAwareItemId != target.id ||
            !itemLink.multiFacetAwareItemDomainType.equalsIgnoreCase(target.domainType)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataFlow not found for the supplied item')
        }
    }

    private Model ensureTargetModelEditable(AdministeredItem target) {
        pathRepository.readParentItems(target)
        target.updatePath()
        Model owningModel = target.owner
        if (!owningModel) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The target item has no version-owning Model')
        }
        pathRepository.readParentItems(owningModel)
        owningModel.updatePath()
        if (owningModel.finalised) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The target model must not be finalised')
        }
        owningModel
    }
}
