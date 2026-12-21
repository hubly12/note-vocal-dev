package kr.noteblock.notevocal.voice;

/** 음질: 자동 picks the engine per phrase by pitch, 가벼움 is oversampling 1 only, 고품질 oversampling 2 only. */
public enum Quality {
    AUTO("자동"), LIGHT("가벼움"), HIGH("고품질");

    public final String label;

    Quality(String label) {
        this.label = label;
    }
}
