import SwiftUI

/// Unit chooser for a Cashu request the user created. Lists the units the
/// request's mint advertises; selecting one re-encodes the request in that unit.
struct CashuRequestUnitPickerSheet: View {
    let units: [String]
    let currentUnit: String
    let onSelect: (String) -> Void

    var body: some View {
        UnitSelectorSheet(units: units, selectedUnit: currentUnit, onSelect: onSelect, title: "Unit", fillsScreen: true)
    }
}
