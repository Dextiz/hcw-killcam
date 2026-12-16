package se.sandr.killcam;

/** Recording player's containers at the event. Null container = unavailable, null slot = empty. */
final class ReplayItems {
  static final int CAPACITY = 28;
  // Head, cape, amulet, ammo, weapon, body, shield, legs, gloves, boots, ring.
  static final int[] WORN = {0, 1, 2, 13, 3, 4, 5, 7, 9, 10, 12};
  static final int MAX_ID = 65534;
  final Stack[] inventory, equipment;

  ReplayItems(Stack[] inventory, Stack[] equipment) {
    this.inventory = inventory;
    this.equipment = equipment;
  }

  static final class Stack {
    final int id, quantity;

    Stack(int id, int quantity) {
      this.id = id;
      this.quantity = quantity;
    }
  }
}
