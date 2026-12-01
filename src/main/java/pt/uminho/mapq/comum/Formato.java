package pt.uminho.mapq.comum;

/**
 * Formatos de ficheiro aceites pelo MAP-Q (RNF12). Cada formato tem a sua rota de validação (DC3).
 * O GTFS-Realtime chega pelo canal de tempo real (C2) e não passa por este pipeline.
 */
public enum Formato {
    GTFS("application/zip"),
    GEOJSON("application/geo+json"),
    CSV("text/csv"),
    KML("application/vnd.google-earth.kml+xml");

    private final String tipoMime;

    Formato(String tipoMime) {
        this.tipoMime = tipoMime;
    }

    public String tipoMime() {
        return tipoMime;
    }
}
