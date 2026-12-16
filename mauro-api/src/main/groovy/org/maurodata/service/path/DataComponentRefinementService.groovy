package org.maurodata.service.path

import groovy.transform.CompileStatic
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.transaction.annotation.Transactional
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.datamodel.DataComponent
import org.maurodata.domain.datamodel.DataModel
import org.maurodata.domain.facet.ItemLink
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Path
import org.maurodata.domain.security.Role
import org.maurodata.persistence.cache.AdministeredItemCacheableRepository
import org.maurodata.persistence.cache.FacetCacheableRepository
import org.maurodata.persistence.cache.ModelCacheableRepository
import org.maurodata.persistence.model.PathRepository
import org.maurodata.security.AccessControlService

/** Owns the refinement link kind; DataFlow consumes/produces rules remain separate. */
@CompileStatic
@Singleton
class DataComponentRefinementService {
    static final String LINK_TYPE = 'has refinement'

    @Inject PathRepository pathRepository
    @Inject AccessControlService accessControlService
    @Inject FacetCacheableRepository.ItemLinkCacheableRepository itemLinkRepository
    @Inject AdministeredItemCacheableRepository.DataComponentCacheableRepository dataComponentRepository
    @Inject ModelCacheableRepository.DataModelCacheableRepository dataModelRepository

    List<ItemLink> list(UUID dataModelId, UUID refinedComponentId) {
        DataModel dataModel = requireDataModel(dataModelId, Role.READER)
        DataComponent refined = requireComponent(dataModel, refinedComponentId)
        accessControlService.checkRole(Role.READER, refined)
        itemLinkRepository.readAllByMultiFacetAwareItemIdAndType(refined.id, LINK_TYPE) as List<ItemLink>
    }

    List<DataComponent> listRoots(UUID dataModelId) {
        DataModel dataModel = requireDataModel(dataModelId, Role.READER)
        List<DataComponent> components = dataComponentRepository.readAllByDataModel(dataModel) ?: []
        List<DataComponent> roots = components.findAll { DataComponent component ->
            itemLinkRepository.readAllByMultiFacetAwareItemIdAndType(component.id, LINK_TYPE).isEmpty()
        }
        roots.each { DataComponent component ->
            pathRepository.readParentItems(component)
            component.updatePath()
            component.updateBreadcrumbs()
            component.dataComponentItems = []
        }
        roots
    }

    @Transactional
    ItemLink create(UUID dataModelId, UUID refinedComponentId, String abstractComponentPath,
                    Map<String, String> metadata = [:]) {
        DataModel dataModel = requireDataModel(dataModelId, Role.EDITOR)
        DataComponent refined = requireComponent(dataModel, refinedComponentId)
        accessControlService.checkRole(Role.EDITOR, refined)
        if (!abstractComponentPath?.trim()) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'A path to the abstract DataComponent is required')
        }
        if (itemLinkRepository.readAllByMultiFacetAwareItemIdAndType(refined.id, LINK_TYPE)) {
            throw new HttpStatusException(HttpStatus.CONFLICT, 'This DataComponent already has a refinement source')
        }

        DataComponent abstractComponent = resolveSameDataModelComponent(dataModel, abstractComponentPath)
        if (abstractComponent.id == refined.id) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'A DataComponent cannot refine itself')
        }
        Path sourcePath = abstractComponent.path.localPath()
        if (itemLinkRepository.readAllByMultiFacetAwareItemIdAndType(refined.id, LINK_TYPE)
            .any { ItemLink link -> link.path?.toString() == sourcePath.toString() }) {
            throw new HttpStatusException(HttpStatus.CONFLICT, 'This refinement link already exists')
        }

        itemLinkRepository.save(new ItemLink(type: LINK_TYPE, path: sourcePath, metadata: metadata ?: [:]).tap {
            multiFacetAwareItem = refined
            multiFacetAwareItemId = refined.id
            multiFacetAwareItemDomainType = refined.domainType
            updateCreationProperties()
            catalogueUser = accessControlService.getUser()
        })
    }

    @Transactional
    boolean delete(UUID dataModelId, UUID refinedComponentId, UUID linkId) {
        DataModel dataModel = requireDataModel(dataModelId, Role.EDITOR)
        DataComponent refined = requireComponent(dataModel, refinedComponentId)
        accessControlService.checkRole(Role.EDITOR, refined)
        ItemLink link = itemLinkRepository.readById(linkId)
        if (!link || link.type != LINK_TYPE || link.multiFacetAwareItemId != refined.id ||
            !link.multiFacetAwareItemDomainType.equalsIgnoreCase(refined.domainType)) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'Refinement link not found for the supplied DataComponent')
        }
        itemLinkRepository.delete(link) > 0
    }

    private DataModel requireDataModel(UUID id, Role role) {
        DataModel dataModel = dataModelRepository.readById(id)
        if (!dataModel) throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataModel not found')
        accessControlService.checkRole(role, dataModel)
        dataModel
    }

    private DataComponent requireComponent(DataModel dataModel, UUID id) {
        DataComponent component = dataComponentRepository.readById(id)
        if (!component || component.dataModel?.id != dataModel.id) {
            throw new HttpStatusException(HttpStatus.NOT_FOUND, 'DataComponent not found in the supplied DataModel')
        }
        pathRepository.readParentItems(component)
        component.updatePath()
        component
    }

    private DataComponent resolveSameDataModelComponent(DataModel dataModel, String componentPath) {
        Path relativePath
        try {
            relativePath = Path.fromPathRootedAtFirstModelIdentifier(componentPath)
        } catch (IllegalArgumentException e) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Invalid DataComponent path: ${e.message}")
        }
        if (relativePath.isAbsolute() || !relativePath.nodes || relativePath.nodes.size() != 1 ||
            !relativePath.nodes[0].prefix.equalsIgnoreCase('dcp')) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                'The refinement path must be a relative DataComponent path in the same DataModel')
        }
        pathRepository.readParentItems(dataModel)
        dataModel.updatePath()
        Path.PathNode modelNode = dataModel.path?.lastPathNode()
        if (!modelNode) throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY, 'The DataModel has no path')
        Path fullPath = new Path(([modelNode] + relativePath.nodes) as List<Path.PathNode>)
        AdministeredItem resolved = pathRepository.findResourcesByPathFromRootResource(dataModel, fullPath)
        if (!(resolved instanceof DataComponent) || ((DataComponent) resolved).dataModel?.id != dataModel.id) {
            throw new HttpStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                'The refinement path must resolve to a DataComponent in the same DataModel')
        }
        pathRepository.readParentItems(resolved)
        resolved.updatePath()
        (DataComponent) resolved
    }
}
