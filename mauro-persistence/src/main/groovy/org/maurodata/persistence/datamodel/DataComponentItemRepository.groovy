package org.maurodata.persistence.datamodel

import groovy.transform.CompileStatic
import io.micronaut.core.annotation.Nullable
import io.micronaut.data.jdbc.annotation.JdbcRepository
import io.micronaut.data.model.query.builder.sql.Dialect
import org.maurodata.domain.datamodel.DataComponent
import org.maurodata.domain.datamodel.DataComponentItem
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.persistence.model.ModelItemRepository

@CompileStatic
@JdbcRepository(dialect = Dialect.POSTGRES)
abstract class DataComponentItemRepository implements ModelItemRepository<DataComponentItem> {
    @Override
    @Nullable
    List<DataComponentItem> findAllByParent(AdministeredItem parent) {
        readAllByDataComponent((DataComponent) parent)
    }

    @Override
    @Nullable
    List<DataComponentItem> readAllByParent(AdministeredItem parent) {
        readAllByDataComponent((DataComponent) parent)
    }

    @Override
    @Nullable
    List<DataComponentItem> findAllByParentAndPathIdentifier(UUID parentId, String pathIdentifier) {
        findAllByDataComponentIdAndLabel(parentId, pathIdentifier)
    }

    @Nullable
    abstract List<DataComponentItem> findAllByDataComponentIdAndLabel(UUID dataComponentId, String label)

    @Nullable
    abstract List<DataComponentItem> readAllByDataComponent(DataComponent dataComponent)

    @Nullable
    abstract List<DataComponentItem> readAllByDataComponentIdIn(Collection<UUID> dataComponentIds)

    @Nullable
    abstract List<UUID> readAllIdByDataComponentIdIn(Collection<UUID> dataComponentIds)

    abstract void deleteAllByDataComponentIdIn(Collection<UUID> dataComponentIds)

    @Override
    @Nullable
    abstract List<DataComponentItem> findAllByLabel(String label)

    @Override
    Boolean handlesPathPrefix(String pathPrefix) { 'dci'.equalsIgnoreCase(pathPrefix) }

    @Override
    Class<DataComponentItem> getDomainClass() { DataComponentItem }
}
