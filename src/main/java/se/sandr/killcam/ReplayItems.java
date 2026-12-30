package se.sandr.killcam;

import lombok.AllArgsConstructor;

@AllArgsConstructor
final class ReplayItems {
  static final int CAPACITY = 28;
  static final int[] WORN = {0, 1, 2, 13, 3, 4, 5, 7, 9, 10, 12};
  static final int MAX_ID = 65534;
  final Stack[] inventory, equipment;

  static int[] worn(Stack[] items) {
    return items == null ? null : PovCapture.slots(new int[WORN.length * 2], items);
  }

  @AllArgsConstructor
  static final class Stack {
    final int id, quantity;
  }
}
