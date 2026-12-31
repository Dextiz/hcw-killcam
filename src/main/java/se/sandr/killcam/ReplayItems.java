package se.sandr.killcam;

import lombok.AllArgsConstructor;

@AllArgsConstructor
final class ReplayItems{
 static final int CAPACITY=28;
 static final int[] WORN={0,1,2,13,3,4,5,7,9,10,12};
 static final int MAX_ID=65534;

 // Pairs of id and quantity. Only a zero quantity denotes an empty slot.
 final int[] inventory,equipment;
}
