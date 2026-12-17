package org.maurodata.service.link

import groovy.transform.CompileStatic
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.maurodata.domain.datamodel.DataModel
import org.maurodata.domain.facet.ItemLink
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Path
import org.maurodata.persistence.cache.FacetCacheableRepository
import org.maurodata.persistence.facet.dto.ItemLinkGraphRow
import org.maurodata.service.path.DataComponentRefinementService

/** Graph adapter for the Component refinement relationship. */
@CompileStatic
@Singleton
class DataComponentRefinementItemLinkGraphProvider implements ItemLinkGraphProvider {
    @Inject FacetCacheableRepository.ItemLinkCacheableRepository itemLinkRepository

    @Override
    String getType() { DataComponentRefinementService.LINK_TYPE }

    @Override
    String getLabel() { 'Component refinement' }

    @Override
    List<ItemLinkGraphReference> findLinksOwnedByTargets(Collection<UUID> targetIds) {
        if (!targetIds) return []
        (itemLinkRepository.readGraphRowsByMultiFacetAwareItemIdInAndType(targetIds, type) ?: []).collect { ItemLinkGraphRow row ->
            toReference(row)
        }
    }

    @Override
    List<ItemLinkGraphReference> findLinksOwnedByDirectChildren(AdministeredItem parent) {
        if (!(parent instanceof DataModel)) return []
        (itemLinkRepository.readGraphRowsOwnedByDataModelChildren(parent.id, type) ?: []).collect { ItemLinkGraphRow row ->
            toReference(row)
        }
    }

    @Override
    List<ItemLinkGraphReference> findLinksFromSources(Collection<AdministeredItem> sources) {
        List<String> paths = (sources ?: [] as Collection<AdministeredItem>).collectMany { AdministeredItem source ->
            source.path ? [source.path.localPath().toString(), source.path.toString()].unique() : []
        }.unique()
        if (!paths) return []
        Set<ItemLink> links = itemLinkRepository.readAllByTypeAndPathIn(type, paths) as Set<ItemLink>
        (links ?: [] as Set<ItemLink>).collect { ItemLink link ->
            new ItemLinkGraphReference(id: link.id, targetId: link.multiFacetAwareItemId,
                targetDomainType: link.multiFacetAwareItemDomainType, type: link.type,
                sourcePath: link.path ? new Path(link.path.toString()) : null, metadata: link.metadata ?: [:])
        }
    }

    private static ItemLinkGraphReference toReference(ItemLinkGraphRow row) {
        new ItemLinkGraphReference(id: row.id, targetId: row.targetId,
            targetDomainType: row.targetDomainType, type: row.type,
            sourcePath: row.path ? new Path(row.path) : null, metadata: row.metadata ?: [:])
    }
}
