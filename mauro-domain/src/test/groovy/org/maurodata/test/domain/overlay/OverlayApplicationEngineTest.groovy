package org.maurodata.test.domain.overlay

import org.maurodata.domain.datamodel.DataElement
import org.maurodata.domain.overlay.OverlayAction
import org.maurodata.domain.overlay.OverlayApplicationEngine
import org.maurodata.domain.overlay.OverlayApplicationFailure
import spock.lang.Specification
import spock.lang.Unroll

class OverlayApplicationEngineTest extends Specification {
    OverlayApplicationEngine engine = new OverlayApplicationEngine()

    @Unroll
    void 'empty values follow Overlay overwrite semantics for #value'() {
        expect:
        OverlayApplicationEngine.isEmptyValue(value) == empty

        where:
        value | empty
        null  | true
        ''    | true
        '  '  | true
        []    | true
        [:]   | true
        false | false
        0     | false
        '0'   | false
    }

    void 'dry run validates and previews converted value actions without mutating the item'() {
        given:
        DataElement item = new DataElement(minMultiplicity: null)

        when:
        def outcome = engine.applyAction(item,
            new OverlayAction(type: 'value', field: 'minMultiplicity', value: '3'), 'minMultiplicity', true)

        then:
        outcome.accepted
        !outcome.itemChanged
        item.minMultiplicity == null
    }

    void 'dry run rejects a value that cannot be converted for the matched property'() {
        when:
        engine.applyAction(new DataElement(minMultiplicity: null),
            new OverlayAction(type: 'value', field: 'minMultiplicity', value: 'three'), 'minMultiplicity', true)

        then:
        OverlayApplicationFailure failure = thrown()
        failure.kind == OverlayApplicationFailure.Kind.UNPROCESSABLE_ENTITY
    }
}
