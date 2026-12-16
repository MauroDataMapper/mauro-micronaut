package org.maurodata.domain.datamodel

import com.fasterxml.jackson.annotation.JsonIgnore
import groovy.transform.AutoClone
import groovy.transform.CompileStatic
import groovy.transform.MapConstructor
import io.micronaut.core.annotation.Introspected
import io.micronaut.data.annotation.MappedEntity
import io.micronaut.data.annotation.Transient
import jakarta.validation.constraints.NotBlank
import org.maurodata.domain.diff.DiffBuilder
import org.maurodata.domain.diff.DiffableItem
import org.maurodata.domain.diff.ObjectDiff
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Item
import org.maurodata.domain.model.ItemUtils
import org.maurodata.domain.model.Model
import org.maurodata.domain.model.ModelItem
import org.maurodata.visitor.DomainVisitor

/** A pathable, typed value or port owned by a DataComponent. */
@CompileStatic
@AutoClone(excludes = ['dataComponent'])
@Introspected
@MappedEntity(schema = 'datamodel', value = 'data_component_item')
@MapConstructor(includeSuperFields = true, includeSuperProperties = true, noArg = true)
class DataComponentItem extends ModelItem<DataComponent> implements DiffableItem<DataComponentItem> {
    @NotBlank
    String kind

    /** Optional data type label; intentionally open rather than tied to SQL types. */
    String dataType

    /** String representation used for literal and parameter values. */
    String value

    @JsonIgnore
    DataComponent dataComponent

    @Override
    <T> T accept(DomainVisitor<T> visitor) { visitor.visitDataComponentItem(this) }

    @Override
    @Transient
    @JsonIgnore
    AdministeredItem getParent() { dataComponent }

    @Override
    @Transient
    @JsonIgnore
    void setParent(AdministeredItem parent) { dataComponent = parent as DataComponent }

    @Override
    @Transient
    @JsonIgnore
    Model getOwner() { dataComponent?.owner ?: super.getOwner() }

    @Override
    @Transient
    @JsonIgnore
    String getPathPrefix() { 'dci' }

    @Override
    @Transient
    @JsonIgnore
    String getPathIdentifier() { label }

    @Override
    @Transient
    @JsonIgnore
    String getDiffIdentifier() {
        dataComponent ? "${dataComponent.diffIdentifier}|${pathNodeString}" : pathNodeString
    }

    @Override
    @Transient
    @JsonIgnore
    ObjectDiff<DataComponentItem> diff(DataComponentItem other, String lhsPathRoot, String rhsPathRoot) {
        ObjectDiff<DataComponentItem> result = DiffBuilder.objectDiff(DataComponentItem)
            .leftHandSide(id?.toString(), this).rightHandSide(other.id?.toString(), other)
        result.label = label
        result.appendString('kind', kind, other.kind, this, other)
        result.appendString('dataType', dataType, other.dataType, this, other)
        result.appendString('value', value, other.value, this, other)
        result
    }

    @Override
    void copyInto(Item into) {
        super.copyInto(into)
        DataComponentItem copy = (DataComponentItem) into
        copy.dataComponent = ItemUtils.copyItem(dataComponent, copy.dataComponent)
        copy.kind = kind
        copy.dataType = dataType
        copy.value = value
    }

    @Override
    Item shallowCopy() {
        DataComponentItem copy = new DataComponentItem()
        copyInto(copy)
        copy
    }
}
