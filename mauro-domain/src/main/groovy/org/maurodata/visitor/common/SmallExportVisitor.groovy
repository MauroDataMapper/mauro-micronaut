package org.maurodata.visitor.common

import groovy.transform.CompileStatic
import org.maurodata.domain.model.AdministeredItem
import org.maurodata.domain.model.Item
import org.maurodata.domain.model.Model
import org.maurodata.visitor.GenericDomainTraversalVisitor
import org.maurodata.visitor.ItemHandler

import java.time.Instant

@CompileStatic
class SmallExportVisitor extends GenericDomainTraversalVisitor implements ItemHandler {

    private final Deque<VersioningContext> contextStack = new ArrayDeque<>()
    private final boolean clearOtherExportFields
    private VersioningContext currentContext = VersioningContext.none()

    SmallExportVisitor() {
        this(true)
    }

    SmallExportVisitor(boolean clearOtherExportFields) {
        this.clearOtherExportFields = clearOtherExportFields
        addHandler(this)
    }

    void beginRoot(Item root) {
        beginRoot(root, Collections.<Model>emptySet())
    }

    void beginRoot(Item root, Set<Model> includedVersionedFolders) {
        contextStack.clear()
        currentContext = VersioningContext.none()
        if (root instanceof Model) {
            Model owner = ExportDateSupport.versionedFolderOwner((Model) root)
            if (owner) {
                ExportDateSupport.ensureOwnerDates(owner)
                currentContext = new VersioningContext(
                    true,
                    includedVersionedFolders.contains(owner),
                    owner.dateCreated,
                    owner.lastUpdated
                )
            }
        }
    }

    void endRoot() {
        contextStack.clear()
        currentContext = VersioningContext.none()
    }

    @Override
    void enter(Item item) {
        if (item instanceof Model) {
            contextStack.push(currentContext)
            Model model = (Model) item
            if (model.domainType == 'VersionedFolder') {
                ExportDateSupport.ensureOwnerDates(model)
                currentContext = new VersioningContext(true, true, model.dateCreated, model.lastUpdated)
            } else if (currentContext.hasVersionedFolderAncestor &&
                currentContext.versionedFolderAncestorIncluded) {
                ExportDateSupport.clearDates(item)
            } else if (currentContext.hasVersionedFolderAncestor) {
                ExportDateSupport.ensureModelDates(
                    model,
                    currentContext.ownerDateCreated,
                    currentContext.ownerLastUpdated
                )
            } else {
                ExportDateSupport.ensureOwnerDates(model)
            }
        } else {
            ExportDateSupport.clearDates(item)
        }
        if (!clearOtherExportFields) {
            return
        }
        item.version = null
        item.catalogueUser = null
        if (item instanceof AdministeredItem) {
            ((AdministeredItem) item).edits = []
        }
        if (item instanceof Model) {
            Model model = (Model) item
            model.readableByAuthenticatedUsers = null
            model.readableByEveryone = null
            model.finalised = null
            model.modelType = null
            model.deleted = null
        }
    }

    @Override
    void leave(Item item) {
        if (item instanceof Model && !contextStack.isEmpty()) {
            currentContext = contextStack.pop()
        }
    }

    @CompileStatic
    private static final class VersioningContext {
        final boolean hasVersionedFolderAncestor
        final boolean versionedFolderAncestorIncluded
        final Instant ownerDateCreated
        final Instant ownerLastUpdated

        VersioningContext(boolean hasVersionedFolderAncestor,
                          boolean versionedFolderAncestorIncluded,
                          Instant ownerDateCreated,
                          Instant ownerLastUpdated) {
            this.hasVersionedFolderAncestor = hasVersionedFolderAncestor
            this.versionedFolderAncestorIncluded = versionedFolderAncestorIncluded
            this.ownerDateCreated = ownerDateCreated
            this.ownerLastUpdated = ownerLastUpdated
        }

        static VersioningContext none() {
            new VersioningContext(false, false, null, null)
        }
    }
}
