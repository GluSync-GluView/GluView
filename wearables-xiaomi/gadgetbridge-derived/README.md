🌐 **English** · [Português](README.pt-BR.md)

# Gadgetbridge-derived (AGPL-3.0) - F7.4

This directory holds references/files copied from Gadgetbridge (AGPL-3.0, https://codeberg.org/Freeyourgadget/Gadgetbridge) for porting support for
Mi Band 7/8/9 and newer Xiaomi devices. The original files keep their license headers when copied into the module's compiled source code.

Coordinators inspected in the local clone `C:\claude\_research\gadgetbridge`: `devices/xiaomi/watches/MiBand7ProCoordinator.java`,
`MiBand8Coordinator.java`, `MiBand8ProCoordinator.java`, `MiBand9Coordinator.java`, `MiBand9ProCoordinator.java`.

At this stage the copied coordinators were not integrated into the build because they depend on Gadgetbridge's base classes/resources; the
module's compilable integration is in `src/main/java/com/gluview/wearables/xiaomi/`, with the maturity **Not tested with real hardware**.
