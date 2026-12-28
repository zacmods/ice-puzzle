package dev.icepuzzle;

/**
 * The two campaigns. Each has its own boards folder
 * (src/main/resources/icepuzzle_boards/<id>/NN.txt) and its own way of playing.
 */
public enum Campaign {
	/** Faithful to the original: watch the board, steer Dana. Flat 2D boards. */
	CLASSIC("classic", "Classic", true),
	/** You're on the board yourself, with the Ice Wand. Room for 3D boards later. */
	FIRST_PERSON("firstperson", "First Person", false);

	public final String id;
	public final String displayName;
	public final boolean puppet;

	Campaign(String id, String displayName, boolean puppet) {
		this.id = id;
		this.displayName = displayName;
		this.puppet = puppet;
	}

	public static Campaign byId(String id) {
		for (Campaign c : values()) {
			if (c.id.equals(id)) {
				return c;
			}
		}
		return CLASSIC;
	}
}
