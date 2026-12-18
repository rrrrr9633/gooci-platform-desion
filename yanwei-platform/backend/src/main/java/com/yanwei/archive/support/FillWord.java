package com.yanwei.archive.support;

/**
 * @ClassName FillWord
 * @Description 页图上的一块 OCR 字。nx/ny 是中心点百分比，nw/nh 是宽高百分比
 */
public final class FillWord {

    public final String text;
    public final double nx;
    public final double ny;
    public final double nw;
    public final double nh;
    public final String axis;

    public FillWord(String text, double nx, double ny, double nw, double nh) {
        this(text, nx, ny, nw, nh, "");
    }

    public FillWord(String text, double nx, double ny, double nw, double nh, String axis) {
        this.text = text == null ? "" : text;
        this.nx = nx;
        this.ny = ny;
        this.nw = nw;
        this.nh = nh;
        this.axis = axis == null ? "" : axis;
    }
}
