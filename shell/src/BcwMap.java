package __PACKAGE__;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * BCW Map: BCW's own accessible map, built for blind members
 * first and large, high-contrast and simple for partially
 * sighted members. No Google Maps is needed or used.
 *
 * What it does:
 *  - Where am I: GPS position, nearest saved place, and the
 *    address OpenStreetMap gives for this spot, spoken in the
 *    phone's own text-to-speech voice.
 *  - Easy place search through OpenStreetMap Nominatim (free,
 *    no key), biased to the member's area, with recent
 *    searches and one-tap nearby categories (mosque, hospital,
 *    pharmacy, bank, market, bus stop, school, police).
 *  - Saved places: save this place with your own name from
 *    current GPS, rename, delete, share, export to the BCW
 *    Map Places folder. Saved places work offline for
 *    direction and distance.
 *  - Spoken guidance: walking route from the free OSRM
 *    routing service over OpenStreetMap data when internet is
 *    available, with turn instructions, distance, compass and
 *    clock direction ("2 o'clock"). If routing fails, guidance
 *    falls back to honest straight-line direction and says so.
 *    Off-route is detected against the route line and spoken
 *    with the clock direction back to the route, plus a
 *    Recalculate button. Guidance runs in a foreground service
 *    with a shade entry and Stop action, so it continues with
 *    the screen off.
 *  - Visual map: a large high-contrast schematic - thick route
 *    line, big own-position marker with heading, target,
 *    saved places, north arrow and distance rings - with zoom
 *    and centre buttons. It is a simple shape map, not a
 *    street-by-street picture, and says so.
 *
 * Honest limits, told in the tool: GPS is usually 5 to 15
 * metres off and worse indoors; OpenStreetMap data in small
 * towns may be sparse or out of date; search and road routing
 * need internet; guidance is an aid, not a replacement for a
 * cane, hearing and care at roads.
 *
 * Coordinator registration:
 *  - tool entry screen(act); feature key "tool:bcw-map";
 *  - manifest service .BcwMap$GuidanceService, exported=false,
 *    foregroundServiceType "location";
 *  - permissions already present: ACCESS_FINE_LOCATION,
 *    ACCESS_COARSE_LOCATION, INTERNET, POST_NOTIFICATIONS,
 *    FOREGROUND_SERVICE, FOREGROUND_SERVICE_LOCATION.
 *    Background location is NOT requested: guidance starts in
 *    the foreground and its service keeps it running.
 */
public final class BcwMap {
    private BcwMap() {}

    private static final String PREFS = "bcw_map";
    private static final String USER_AGENT =
        "BCW-Tools-Pro/1.0 (Blind Communication World; "
        + "accessible map for blind users)";
    private static long lastNominatimMs;

    // Guidance state shared by UI and service.
    static volatile boolean guiding;
    static volatile String targetName;
    static volatile double targetLat;
    static volatile double targetLon;
    static volatile String guidanceStatus = "";
    static volatile Location lastLocation;
    static volatile float headingDegrees = -1;
    static volatile List<double[]> routeLine =
        Collections.emptyList();
    static volatile List<Step> routeSteps =
        Collections.emptyList();
    private static Runnable uiListener;

    static final class Step {
        String instruction;
        double lat;
        double lon;
        double distanceMeters;
    }

    static final class Place {
        String name;
        double lat;
        double lon;
        String detail;
        long savedAt;
    }

    private static SharedPreferences cachedPrefs;
    private static final Handler MAIN_HANDLER =
        new Handler(Looper.getMainLooper());

    private static SharedPreferences prefs(Context ctx) {
        SharedPreferences prefs = cachedPrefs;
        if (prefs == null) {
            prefs = ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            cachedPrefs = prefs;
        }
        return prefs;
    }

    private static void notifyUi() {
        Runnable listener = uiListener;
        if (listener != null) {
            MAIN_HANDLER.post(listener);
        }
    }

    // ================= Geography words =================

    static double distanceMeters(double lat1, double lon1,
            double lat2, double lon2) {
        float[] result = new float[1];
        Location.distanceBetween(lat1, lon1, lat2, lon2, result);
        return result[0];
    }

    static float bearingDegrees(double lat1, double lon1,
            double lat2, double lon2) {
        Location a = new Location("bcw");
        a.setLatitude(lat1);
        a.setLongitude(lon1);
        Location b = new Location("bcw");
        b.setLatitude(lat2);
        b.setLongitude(lon2);
        float bearing = a.bearingTo(b);
        return bearing < 0 ? bearing + 360 : bearing;
    }

    static String distanceWords(double meters) {
        if (meters < 950) {
            long rounded = Math.round(meters / 5.0) * 5;
            if (rounded < 5) rounded = Math.round(meters);
            return rounded + (rounded == 1 ? " metre" : " metres");
        }
        return String.format(Locale.US, "%.1f kilometres",
            meters / 1000.0);
    }

    static String compassWords(float bearing) {
        String[] names = {"north", "north-east", "east",
            "south-east", "south", "south-west", "west",
            "north-west"};
        int index = Math.round(bearing / 45f) % 8;
        return names[index];
    }

    /** Clock direction relative to the way the phone faces.
     *  Empty when heading is unknown. */
    static String clockWords(float targetBearing, float heading) {
        if (heading < 0) return "";
        float relative = (targetBearing - heading + 360) % 360;
        int clock = Math.round(relative / 30f) % 12;
        if (clock == 0) clock = 12;
        return clock + " o'clock";
    }

    static String directionWords(Location from, double lat,
            double lon, boolean withClock) {
        double distance = distanceMeters(from.getLatitude(),
            from.getLongitude(), lat, lon);
        float bearing = bearingDegrees(from.getLatitude(),
            from.getLongitude(), lat, lon);
        String words = distanceWords(distance) + " to the "
            + compassWords(bearing);
        if (withClock) {
            String clock = clockWords(bearing, headingDegrees);
            if (!clock.isEmpty()) words += ", " + clock;
        }
        return words;
    }

    // ================= Saved places =================

    private static final Object PLACES_LOCK = new Object();
    private static String cachedPlacesRaw;
    private static List<Place> cachedPlaces;

    static List<Place> savedPlaces(Context ctx) {
        String raw = prefs(ctx).getString("saved_places", "[]");
        synchronized (PLACES_LOCK) {
            if (cachedPlaces != null
                    && raw.equals(cachedPlacesRaw)) {
                return new ArrayList<Place>(cachedPlaces);
            }
            List<Place> out = new ArrayList<Place>();
            try {
                JSONArray array = new JSONArray(raw);
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.getJSONObject(i);
                    Place place = new Place();
                    place.name = obj.optString("name",
                        "Saved place");
                    place.lat = obj.optDouble("lat");
                    place.lon = obj.optDouble("lon");
                    place.detail = obj.optString("detail", "");
                    place.savedAt = obj.optLong("savedAt");
                    out.add(place);
                }
            } catch (Exception ignored) {}
            cachedPlacesRaw = raw;
            cachedPlaces = out;
            return new ArrayList<Place>(out);
        }
    }

    private static void storePlaces(Context ctx, List<Place> places) {
        try {
            JSONArray array = new JSONArray();
            for (Place place : places) {
                JSONObject obj = new JSONObject();
                obj.put("name", place.name);
                obj.put("lat", place.lat);
                obj.put("lon", place.lon);
                obj.put("detail", place.detail == null
                    ? "" : place.detail);
                obj.put("savedAt", place.savedAt);
                array.put(obj);
            }
            String raw = array.toString();
            prefs(ctx).edit().putString("saved_places", raw)
                .apply();
            synchronized (PLACES_LOCK) {
                cachedPlacesRaw = raw;
                cachedPlaces = new ArrayList<Place>(places);
            }
        } catch (Exception ignored) {}
    }

    private static void addPlace(Context ctx, Place place) {
        List<Place> places = savedPlaces(ctx);
        places.add(0, place);
        storePlaces(ctx, places);
    }

    // ================= Location =================

    private interface LocationCallback {
        void onLocation(Location location, String error);
    }

    private static boolean hasLocationPermission(Context ctx) {
        return ctx.checkSelfPermission(
                "android.permission.ACCESS_FINE_LOCATION")
                == PackageManager.PERMISSION_GRANTED
            || ctx.checkSelfPermission(
                "android.permission.ACCESS_COARSE_LOCATION")
                == PackageManager.PERMISSION_GRANTED;
    }

    private static void ensureLocationPermission(
            final MainActivity act, final Ui.Screen screen,
            final Runnable after) {
        if (hasLocationPermission(act)) {
            after.run();
            return;
        }
        screen.info("Location permission is needed for the map. "
            + "Android will ask now. Choose precise location "
            + "for the best guidance.");
        act.requestNativePermission(
            "android.permission.ACCESS_FINE_LOCATION", new Runnable() {
                public void run() {
                    if (hasLocationPermission(act)) {
                        after.run();
                    } else {
                        screen.err("Location permission was not "
                            + "allowed, so BCW Map cannot find "
                            + "where you are. Saved places are "
                            + "still listed, but distance and "
                            + "guidance need location.");
                    }
                }
            });
    }

    /** One good fix: fresh last-known, else listen briefly. */
    private static void currentLocation(final Context ctx,
            final LocationCallback callback) {
        final LocationManager lm = (LocationManager)
            ctx.getSystemService(Context.LOCATION_SERVICE);
        if (lm == null || !hasLocationPermission(ctx)) {
            callback.onLocation(null,
                "Location is not available on this phone.");
            return;
        }
        Location known = lastLocation;
        if (known != null
                && System.currentTimeMillis() - known.getTime()
                    < 60_000
                && known.hasAccuracy()
                && known.getAccuracy() < 50) {
            callback.onLocation(known, null);
            return;
        }
        Location best = null;
        try {
            for (String provider : lm.getProviders(true)) {
                Location loc = lm.getLastKnownLocation(provider);
                if (loc != null && (best == null
                        || loc.getTime() > best.getTime())) {
                    best = loc;
                }
            }
        } catch (Exception ignored) {}
        long age = best == null ? Long.MAX_VALUE
            : System.currentTimeMillis() - best.getTime();
        if (best != null && age < 60_000
                && best.hasAccuracy() && best.getAccuracy() < 50) {
            lastLocation = best;
            callback.onLocation(best, null);
            return;
        }
        final Location fallback = best;
        final Handler handler = new Handler(Looper.getMainLooper());
        final boolean[] done = {false};
        final LocationListener listener = new LocationListener() {
            public void onLocationChanged(Location location) {
                if (done[0]) return;
                done[0] = true;
                try { lm.removeUpdates(this); }
                catch (Exception ignored) {}
                lastLocation = location;
                callback.onLocation(location, null);
            }
            public void onStatusChanged(String p, int s, Bundle e) {}
            public void onProviderEnabled(String p) {}
            public void onProviderDisabled(String p) {}
        };
        try {
            boolean any = false;
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1000, 0,
                    listener, Looper.getMainLooper());
                any = true;
            }
            if (lm.isProviderEnabled(
                    LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 1000, 0,
                    listener, Looper.getMainLooper());
                any = true;
            }
            if (!any) {
                callback.onLocation(fallback, fallback == null
                    ? "Location is turned off on this phone. "
                        + "Turn on Location in phone settings, "
                        + "then try again."
                    : null);
                return;
            }
        } catch (Exception e) {
            callback.onLocation(fallback, fallback == null
                ? "Location could not be read." : null);
            return;
        }
        handler.postDelayed(new Runnable() {
            public void run() {
                if (done[0]) return;
                done[0] = true;
                try { lm.removeUpdates(listener); }
                catch (Exception ignored) {}
                if (fallback != null) {
                    lastLocation = fallback;
                    callback.onLocation(fallback, null);
                } else {
                    callback.onLocation(null,
                        "GPS could not find you yet. Go outdoors "
                        + "or near a window, wait a little, and "
                        + "try again.");
                }
            }
        }, 20000);
    }

    // ================= OpenStreetMap / OSRM =================

    /** Blocking HTTP GET with the identifying user agent the
     *  OpenStreetMap services require. Background thread only. */
    private static String httpGet(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
            new URL(url).openConnection();
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        int code = conn.getResponseCode();
        InputStream in = code >= 200 && code < 300
            ? conn.getInputStream() : conn.getErrorStream();
        if (in == null) {
            conn.disconnect();
            throw new Exception("HTTP " + code);
        }
        if ("gzip".equalsIgnoreCase(conn.getContentEncoding())) {
            in = new GZIPInputStream(in);
        }
        BufferedReader reader = new BufferedReader(
            new InputStreamReader(in, "UTF-8"));
        StringBuilder body = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) body.append(line);
        reader.close();
        conn.disconnect();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code);
        }
        return body.toString();
    }

    /** Nominatim policy is at most one request a second. */
    private static synchronized void nominatimPace()
            throws Exception {
        long wait = lastNominatimMs + 1100
            - SystemClock.elapsedRealtime();
        if (wait > 0) Thread.sleep(wait);
        lastNominatimMs = SystemClock.elapsedRealtime();
    }

    private static List<Place> searchPlaces(String query,
            Location near, boolean bounded) throws Exception {
        nominatimPace();
        StringBuilder url = new StringBuilder(
            "https://nominatim.openstreetmap.org/search"
            + "?format=jsonv2&limit=12&addressdetails=1&q=")
            .append(URLEncoder.encode(query, "UTF-8"));
        if (near != null) {
            double dLat = 0.09;
            double dLon = 0.09 / Math.max(0.2,
                Math.cos(Math.toRadians(near.getLatitude())));
            url.append("&viewbox=")
                .append(near.getLongitude() - dLon).append(',')
                .append(near.getLatitude() + dLat).append(',')
                .append(near.getLongitude() + dLon).append(',')
                .append(near.getLatitude() - dLat);
            if (bounded) url.append("&bounded=1");
        }
        JSONArray array = new JSONArray(httpGet(url.toString()));
        List<Place> out = new ArrayList<Place>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject obj = array.getJSONObject(i);
            Place place = new Place();
            String display = obj.optString("display_name", "");
            String name = obj.optString("name", "");
            place.name = name.isEmpty()
                ? firstPart(display) : name;
            place.detail = display;
            place.lat = obj.optDouble("lat");
            place.lon = obj.optDouble("lon");
            out.add(place);
        }
        if (near != null) {
            final Location from = near;
            Collections.sort(out, new Comparator<Place>() {
                public int compare(Place a, Place b) {
                    return Double.compare(
                        distanceMeters(from.getLatitude(),
                            from.getLongitude(), a.lat, a.lon),
                        distanceMeters(from.getLatitude(),
                            from.getLongitude(), b.lat, b.lon));
                }
            });
        }
        return out;
    }

    private static String firstPart(String display) {
        int comma = display.indexOf(',');
        return comma > 0 ? display.substring(0, comma) : display;
    }

    private static String reverseGeocode(Location location)
            throws Exception {
        nominatimPace();
        String url = "https://nominatim.openstreetmap.org/reverse"
            + "?format=jsonv2&zoom=18&lat=" + location.getLatitude()
            + "&lon=" + location.getLongitude();
        JSONObject obj = new JSONObject(httpGet(url));
        String display = obj.optString("display_name", "");
        return display.isEmpty() ? null : display;
    }

    /** Walking route with turn steps. Throws when unavailable;
     *  the caller falls back to straight-line guidance. */
    private static void fetchRoute(Location from, double toLat,
            double toLon) throws Exception {
        String url = "https://router.project-osrm.org/route/v1/foot/"
            + from.getLongitude() + "," + from.getLatitude()
            + ";" + toLon + "," + toLat
            + "?overview=full&geometries=geojson&steps=true";
        JSONObject obj = new JSONObject(httpGet(url));
        JSONArray routes = obj.optJSONArray("routes");
        if (routes == null || routes.length() == 0) {
            throw new Exception("No route");
        }
        JSONObject route = routes.getJSONObject(0);
        JSONArray coords = route.getJSONObject("geometry")
            .getJSONArray("coordinates");
        // Cap the stored line: a long route can carry many
        // thousands of points, and every point is scanned for
        // off-route on each GPS fix and drawn on the map.
        // Stride-sampling keeps the shape; steps stay exact.
        int stride = Math.max(1,
            (coords.length() + 1499) / 1500);
        List<double[]> line = new ArrayList<double[]>();
        for (int i = 0; i < coords.length(); i += stride) {
            JSONArray pair = coords.getJSONArray(i);
            line.add(new double[]{pair.getDouble(1),
                pair.getDouble(0)});
        }
        if (coords.length() > 1
                && (coords.length() - 1) % stride != 0) {
            JSONArray pair = coords.getJSONArray(
                coords.length() - 1);
            line.add(new double[]{pair.getDouble(1),
                pair.getDouble(0)});
        }
        List<Step> steps = new ArrayList<Step>();
        JSONArray legs = route.getJSONArray("legs");
        for (int l = 0; l < legs.length(); l++) {
            JSONArray legSteps = legs.getJSONObject(l)
                .getJSONArray("steps");
            for (int i = 0; i < legSteps.length(); i++) {
                JSONObject stepObj = legSteps.getJSONObject(i);
                JSONObject maneuver = stepObj
                    .getJSONObject("maneuver");
                JSONArray at = maneuver.getJSONArray("location");
                Step step = new Step();
                step.lat = at.getDouble(1);
                step.lon = at.getDouble(0);
                step.distanceMeters = stepObj.optDouble(
                    "distance", 0);
                step.instruction = instructionWords(stepObj,
                    maneuver);
                steps.add(step);
            }
        }
        routeLine = line;
        routeSteps = steps;
    }

    private static String instructionWords(JSONObject stepObj,
            JSONObject maneuver) {
        String type = maneuver.optString("type", "");
        String modifier = maneuver.optString("modifier", "");
        String road = stepObj.optString("name", "");
        String roadWords = road.isEmpty() ? "" : " on " + road;
        if ("depart".equals(type)) {
            return "Start walking" + roadWords;
        }
        if ("arrive".equals(type)) return "You have arrived";
        if ("roundabout".equals(type) || "rotary".equals(type)) {
            return "At the roundabout, take the exit"
                + roadWords;
        }
        if ("turn".equals(type) || "end of road".equals(type)
                || "fork".equals(type) || "merge".equals(type)
                || "on ramp".equals(type) || "off ramp".equals(type)) {
            String turn = modifier.replace('-', ' ');
            if (turn.isEmpty()) turn = "straight";
            return "Turn " + turn + roadWords;
        }
        if ("continue".equals(type) || "new name".equals(type)) {
            return "Continue straight" + roadWords;
        }
        return "Continue" + roadWords;
    }

    // ================= Screens =================

    /** BCW Map home: categories, never one long list. */
    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "BCW Map");
        screen.hint("Spoken guidance and saved places, with a "
            + "large simple map. No Google Maps needed.");
        screen.placeStatus();
        if (guiding) {
            screen.ok("Guiding you to " + targetName + ". "
                + guidanceStatus);
            screen.button("Guidance controls for " + targetName,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return guidanceScreen(act);
                            }
                        });
                    }
                });
        }
        screen.subheading("Where and find");
        screen.button("Where am I", new Ui.Action() {
            public void run() {
                ensureLocationPermission(act, screen, new Runnable() {
                    public void run() { whereAmI(act, screen); }
                });
            }
        });
        screen.button("Find a place. Search by name",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return searchScreen(act);
                        }
                    });
                }
            });
        screen.button("Nearby places. Mosque, hospital, pharmacy "
            + "and more", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return nearbyScreen(act);
                    }
                });
            }
        });
        screen.subheading("My places");
        final int savedCount = savedPlaces(act).size();
        screen.button("Saved places, total " + savedCount
            + (savedCount == 1 ? " place" : " places"),
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return savedScreen(act);
                        }
                    });
                }
            });
        screen.button("Save this place with my own name",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return saveHereScreen(act);
                        }
                    });
                }
            });
        screen.subheading("Map and settings");
        screen.button("Large map view", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return mapViewScreen(act);
                    }
                });
            }
        });
        screen.button("Map settings. Voice, guidance and location",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return settingsScreen(act);
                        }
                    });
                }
            });
        screen.button("Map limits, told honestly",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return limitsScreen(act);
                        }
                    });
                }
            });
        return screen;
    }

    private static void whereAmI(final MainActivity act,
            final Ui.Screen screen) {
        screen.info("Finding where you are, please wait");
        currentLocation(act, new LocationCallback() {
            public void onLocation(final Location location,
                    String error) {
                if (location == null) {
                    screen.err(error);
                    return;
                }
                StringBuilder words = new StringBuilder();
                Place nearest = null;
                double nearestDistance = Double.MAX_VALUE;
                for (Place place : savedPlaces(act)) {
                    double d = distanceMeters(location.getLatitude(),
                        location.getLongitude(), place.lat, place.lon);
                    if (d < nearestDistance) {
                        nearestDistance = d;
                        nearest = place;
                    }
                }
                if (nearest != null) {
                    words.append("You are ")
                        .append(directionWords(location, nearest.lat,
                            nearest.lon, false))
                        .append(" from your saved place ")
                        .append(nearest.name).append(". ");
                }
                if (location.hasAccuracy()) {
                    words.append("GPS accuracy about ")
                        .append(distanceWords(location.getAccuracy()))
                        .append(". ");
                }
                final String local = words.toString();
                screen.info(local + "Asking OpenStreetMap for the "
                    + "address here, please wait");
                speak(act, local);
                new Thread(new Runnable() {
                    public void run() {
                        String address = null;
                        try {
                            address = reverseGeocode(location);
                        } catch (Exception ignored) {}
                        final String result = address == null
                            ? local + "OpenStreetMap has no address "
                                + "for this exact spot, or there is "
                                + "no internet. Your position is "
                                + coordinateWords(location) + "."
                            : local + "This place is " + address + ".";
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (act.isCurrent(screen)) {
                                    screen.ok(result);
                                }
                                speak(act, result);
                            }
                        });
                    }
                }, "bcw-whereami").start();
            }
        });
    }

    private static String coordinateWords(Location location) {
        return String.format(Locale.US,
            "latitude %.5f, longitude %.5f",
            location.getLatitude(), location.getLongitude());
    }

    private static Ui.Screen searchScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Find a place");
        screen.hint("Type a place name, for example a mosque, "
            + "hospital, bazaar, village or city. Search uses "
            + "OpenStreetMap and needs internet.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        final EditText[] fieldHolder = new EditText[1];
        EditText field = screen.searchRow("Place name",
            "Type the place name, then Search", new Ui.Action() {
                public void run() {
                    String query = fieldHolder[0].getText()
                        .toString().trim();
                    if (query.isEmpty()) {
                        screen.err("Type a place name first, then "
                            + "tap Search.");
                        return;
                    }
                    runSearch(act, screen, box, query, false);
                }
            }, new Ui.Action() {
                public void run() { box.removeAllViews(); }
            });
        fieldHolder[0] = field;
        screen.add(box, 4);
        screen.placeStatus();
        // Recent searches, newest first.
        List<String> recents = recentSearches(act);
        if (!recents.isEmpty()) {
            screen.subheading("Recent searches");
            for (final String recent : recents) {
                Button btn = screen.button("Search again for "
                    + recent, new Ui.Action() {
                    public void run() {
                        fieldHolder[0].setText(recent);
                        runSearch(act, screen, box, recent, false);
                    }
                });
                Ui.compactListItem(act, btn);
            }
        }
        return screen;
    }

    private static List<String> recentSearches(Context ctx) {
        List<String> out = new ArrayList<String>();
        try {
            JSONArray array = new JSONArray(
                prefs(ctx).getString("recent_searches", "[]"));
            for (int i = 0; i < array.length(); i++) {
                out.add(array.getString(i));
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static void rememberSearch(Context ctx, String query) {
        List<String> recents = recentSearches(ctx);
        recents.remove(query);
        recents.add(0, query);
        while (recents.size() > 8) recents.remove(recents.size() - 1);
        prefs(ctx).edit().putString("recent_searches",
            new JSONArray(recents).toString()).apply();
    }

    private static void runSearch(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final String query, final boolean bounded) {
        ensureLocationPermission(act, screen, new Runnable() {
            public void run() {
                screen.info("Searching for " + query
                    + ", please wait");
                box.removeAllViews();
                currentLocation(act, new LocationCallback() {
                    public void onLocation(final Location location,
                            String error) {
                        new Thread(new Runnable() {
                            public void run() {
                                List<Place> results = null;
                                String failure = null;
                                try {
                                    results = searchPlaces(query,
                                        location, bounded);
                                } catch (Exception e) {
                                    failure = "Search could not "
                                        + "reach OpenStreetMap. "
                                        + "Check internet and try "
                                        + "again. Saved places still "
                                        + "work without internet.";
                                }
                                final List<Place> found = results;
                                final String err = failure;
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        if (!act.isCurrent(screen)) {
                                            return;
                                        }
                                        if (err != null) {
                                            screen.err(err);
                                            return;
                                        }
                                        rememberSearch(act, query);
                                        renderPlaces(act, screen, box,
                                            found, location, query);
                                    }
                                });
                            }
                        }, "bcw-map-search").start();
                    }
                });
            }
        });
    }

    private static void renderPlaces(final MainActivity act,
            final Ui.Screen screen, LinearLayout box,
            List<Place> places, final Location from, String query) {
        box.removeAllViews();
        if (places == null || places.isEmpty()) {
            screen.err("No place found for " + query + ". "
                + "OpenStreetMap may not have it yet, especially "
                + "in small towns. Try a nearby bigger place, or "
                + "save the place yourself when you are there.");
            return;
        }
        screen.ok("Total " + places.size() + " places found for "
            + query + ", nearest first.");
        for (final Place place : places) {
            String label = place.name
                + (from == null ? ""
                    : ", " + directionWords(from, place.lat,
                        place.lon, true))
                + ". " + place.detail;
            Button btn = screen.buttonIn(box, label, 0,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return placeScreen(act, place, false);
                            }
                        });
                    }
                });
            Ui.compactListItem(act, btn);
        }
    }

    private static Ui.Screen nearbyScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Nearby places");
        screen.hint("Choose a kind of place. BCW searches around "
            + "you in OpenStreetMap, nearest first.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        String[][] categories = {
            {"Mosque", "mosque"}, {"Hospital", "hospital"},
            {"Pharmacy", "pharmacy"}, {"Bank", "bank"},
            {"Market and shops", "marketplace"},
            {"Bus stop", "bus stop"}, {"School", "school"},
            {"Police station", "police station"},
            {"Restaurant and food", "restaurant"},
            {"Petrol pump", "fuel station"}};
        for (final String[] category : categories) {
            Button btn = screen.button(category[0],
                new Ui.Action() {
                    public void run() {
                        runSearch(act, screen, box, category[1],
                            true);
                    }
                });
            Ui.compactListItem(act, btn);
        }
        screen.add(box, 4);
        screen.placeStatus();
        return screen;
    }

    private static Ui.Screen savedScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Saved places");
        final List<Place> places = savedPlaces(act);
        if (places.isEmpty()) {
            screen.line("No saved places yet. When you are at "
                + "home, your mosque, office or any place you "
                + "return to, use Save this place with my own "
                + "name, and it will be here, working even "
                + "without internet.");
            return screen;
        }
        screen.hint("Total " + places.size() + " saved places. "
            + "Tap a place to guide you there or change it.");
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        screen.placeStatus();
        final Location initialFrom = lastLocation;
        renderSaved(act, screen, box, places, initialFrom);
        if (hasLocationPermission(act)) {
            currentLocation(act, new LocationCallback() {
                public void onLocation(Location location,
                        String error) {
                    if (location == null
                            || !act.isCurrent(screen)) {
                        return;
                    }
                    // A few metres of GPS drift must not rebuild
                    // the list under the member's swipe.
                    if (initialFrom != null
                            && location.distanceTo(initialFrom)
                                < 25) {
                        return;
                    }
                    renderSaved(act, screen, box, places,
                        location);
                }
            });
        }
        screen.subheading("Keep a copy");
        screen.button("Export saved places to the BCW Map Places "
            + "folder", new Ui.Action() {
            public void run() { exportPlaces(act, screen); }
        });
        return screen;
    }

    private static final int PAGE = 50;

    private static void renderSaved(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            List<Place> places, final Location from) {
        box.removeAllViews();
        final List<Place> sorted = new ArrayList<Place>(places);
        if (from != null) {
            // Distances once, not inside every sort comparison.
            final double[] distances = new double[sorted.size()];
            Integer[] order = new Integer[sorted.size()];
            for (int i = 0; i < sorted.size(); i++) {
                distances[i] = distanceMeters(from.getLatitude(),
                    from.getLongitude(), sorted.get(i).lat,
                    sorted.get(i).lon);
                order[i] = i;
            }
            java.util.Arrays.sort(order,
                new Comparator<Integer>() {
                    public int compare(Integer a, Integer b) {
                        return Double.compare(distances[a],
                            distances[b]);
                    }
                });
            List<Place> byDistance = new ArrayList<Place>(
                sorted.size());
            for (int index : order) {
                byDistance.add(sorted.get(index));
            }
            sorted.clear();
            sorted.addAll(byDistance);
        }
        appendSaved(act, screen, box, sorted, from, 0,
            Math.min(PAGE, sorted.size()));
    }

    private static void appendSaved(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final List<Place> sorted, final Location from,
            int start, final int end) {
        for (int i = start; i < end; i++) {
            final Place place = sorted.get(i);
            String label = place.name + (from == null ? ""
                : ", " + directionWords(from, place.lat, place.lon,
                    true));
            Button btn = screen.buttonIn(box, label, 0,
                new Ui.Action() {
                    public void run() {
                        act.navShow(new Ui.Factory() {
                            public Ui.Screen create() {
                                return placeScreen(act, place, true);
                            }
                        });
                    }
                });
            Ui.compactListItem(act, btn);
            Ui.setStableKey(btn, "bcwplace:" + place.name
                + place.savedAt);
        }
        if (sorted.size() > end) {
            final Button[] moreHolder = new Button[1];
            Button more = screen.buttonIn(box,
                "Show more places. Showing " + end
                + " of total " + sorted.size() + " places", 0,
                new Ui.Action() {
                    public void run() {
                        box.removeView(moreHolder[0]);
                        appendSaved(act, screen, box, sorted, from,
                            end, Math.min(end + PAGE,
                                sorted.size()));
                    }
                });
            moreHolder[0] = more;
            Ui.setStableKey(more, "bcwplace:more");
        }
    }

    private static void exportPlaces(final MainActivity act,
            final Ui.Screen screen) {
        screen.info("Exporting saved places, please wait");
        new Thread(new Runnable() {
            public void run() {
                String error = null;
                String savedName = null;
                try {
                    StringBuilder text = new StringBuilder();
                    text.append("BCW Map saved places\n");
                    for (Place place : savedPlaces(act)) {
                        text.append("\n").append(place.name)
                            .append("\nLatitude ").append(place.lat)
                            .append(", longitude ").append(place.lon)
                            .append("\n");
                        if (place.detail != null
                                && !place.detail.isEmpty()) {
                            text.append(place.detail).append("\n");
                        }
                    }
                    BcwFolders.Created created =
                        BcwFolders.copyToFolder(act,
                            BcwFolders.MAP_PLACES,
                            BcwFolders.timestampName(
                                "BCW Saved Places", "txt"),
                            "text/plain", new ByteArrayInputStream(
                                text.toString().getBytes("UTF-8")));
                    savedName = created.name;
                } catch (Exception e) {
                    error = "Saved places could not be exported.";
                }
                final String err = error;
                final String name = savedName;
                act.runOnUiThread(new Runnable() {
                    public void run() {
                        if (err != null) screen.err(err);
                        else screen.ok("Exported as " + name
                            + " in " + BcwFolders.folder(
                                BcwFolders.MAP_PLACES).spokenPath()
                            + ".");
                    }
                });
            }
        }, "bcw-places-export").start();
    }

    private static Ui.Screen saveHereScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            "Save this place");
        screen.hint("Give this place your own name, for example "
            + "Home, My mosque, or Office gate. BCW saves the "
            + "GPS position where you are standing now.");
        final EditText nameField = screen.field("Place name",
            Ui.INPUT_TEXT, "For example, Home");
        final EditText noteField = screen.field(
            "Note, optional", Ui.INPUT_TEXT,
            "For example, green gate, third house");
        screen.placeStatus();
        screen.button("Save this place now", new Ui.Action() {
            public void run() {
                final String name = nameField.getText().toString()
                    .trim();
                if (name.isEmpty()) {
                    screen.err("Write a name for this place first, "
                        + "in the Place name box above.");
                    Ui.focusForAccessibility(nameField, 600);
                    return;
                }
                ensureLocationPermission(act, screen, new Runnable() {
                    public void run() {
                        screen.info("Finding GPS position, "
                            + "please wait");
                        currentLocation(act, new LocationCallback() {
                            public void onLocation(Location location,
                                    String error) {
                                if (location == null) {
                                    screen.err(error);
                                    return;
                                }
                                Place place = new Place();
                                place.name = name;
                                place.lat = location.getLatitude();
                                place.lon = location.getLongitude();
                                place.detail = noteField.getText()
                                    .toString().trim();
                                place.savedAt =
                                    System.currentTimeMillis();
                                addPlace(act, place);
                                String words = name + " saved. GPS "
                                    + "accuracy about "
                                    + (location.hasAccuracy()
                                        ? distanceWords(
                                            location.getAccuracy())
                                        : "unknown")
                                    + ". It is now in Saved places "
                                    + "and works without internet.";
                                screen.ok(words);
                                speak(act, words);
                            }
                        });
                    }
                });
            }
        });
        return screen;
    }

    /** One place: guide, save, rename, share, delete. */
    private static Ui.Screen placeScreen(final MainActivity act,
            final Place place, final boolean saved) {
        final Ui.Screen screen = new Ui.Screen(act, place.name);
        if (place.detail != null && !place.detail.isEmpty()) {
            screen.line(place.detail);
        }
        final android.widget.TextView distanceLine = screen.line(
            lastLocation == null
                ? "Distance will appear when GPS is ready."
                : "From you, " + directionWords(lastLocation,
                    place.lat, place.lon, true) + ".");
        screen.placeStatus();
        if (hasLocationPermission(act)) {
            currentLocation(act, new LocationCallback() {
                public void onLocation(Location location,
                        String error) {
                    if (location != null && act.isCurrent(screen)) {
                        distanceLine.setText("From you, "
                            + directionWords(location, place.lat,
                                place.lon, true) + ".");
                    }
                }
            });
        }
        screen.button("Guide me to " + place.name,
            new Ui.Action() {
                public void run() {
                    ensureLocationPermission(act, screen,
                        new Runnable() {
                            public void run() {
                                startGuidance(act, place);
                                act.navShow(new Ui.Factory() {
                                    public Ui.Screen create() {
                                        return guidanceScreen(act);
                                    }
                                });
                            }
                        });
                }
            });
        screen.button("Show on large map", new Ui.Action() {
            public void run() {
                targetName = place.name;
                targetLat = place.lat;
                targetLon = place.lon;
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return mapViewScreen(act);
                    }
                });
            }
        });
        if (!saved) {
            screen.button("Save " + place.name
                + " in my saved places", new Ui.Action() {
                public void run() {
                    Place copy = new Place();
                    copy.name = place.name;
                    copy.lat = place.lat;
                    copy.lon = place.lon;
                    copy.detail = place.detail;
                    copy.savedAt = System.currentTimeMillis();
                    addPlace(act, copy);
                    screen.ok(place.name + " saved in Saved "
                        + "places.");
                }
            });
        } else {
            final EditText renameField = screen.field(
                "New name for this place", Ui.INPUT_TEXT,
                "Write the new name, then tap Rename");
            screen.button("Rename this place", new Ui.Action() {
                public void run() {
                    String newName = renameField.getText()
                        .toString().trim();
                    if (newName.isEmpty()) {
                        screen.err("Write the new name first, in "
                            + "the box above.");
                        Ui.focusForAccessibility(renameField, 600);
                        return;
                    }
                    List<Place> places = savedPlaces(act);
                    for (Place p : places) {
                        if (p.savedAt == place.savedAt
                                && p.lat == place.lat
                                && p.lon == place.lon) {
                            p.name = newName;
                        }
                    }
                    storePlaces(act, places);
                    place.name = newName;
                    screen.ok("Renamed to " + newName + ".");
                }
            });
            screen.button("Delete this saved place",
                new Ui.Action() {
                    public void run() {
                        Ui.confirm(act, "Delete saved place "
                            + place.name + "?", new Ui.Action() {
                            public void run() {
                                List<Place> places =
                                    savedPlaces(act);
                                List<Place> kept =
                                    new ArrayList<Place>();
                                for (Place p : places) {
                                    if (!(p.savedAt == place.savedAt
                                            && p.lat == place.lat
                                            && p.lon == place.lon)) {
                                        kept.add(p);
                                    }
                                }
                                storePlaces(act, kept);
                                act.announceCurrent(place.name
                                    + " deleted from saved "
                                    + "places.");
                                act.navBack();
                            }
                        });
                    }
                });
        }
        screen.button("Share this place", new Ui.Action() {
            public void run() {
                try {
                    Intent intent = new Intent(Intent.ACTION_SEND);
                    intent.setType("text/plain");
                    intent.putExtra(Intent.EXTRA_SUBJECT,
                        place.name);
                    intent.putExtra(Intent.EXTRA_TEXT,
                        place.name + "\n"
                        + (place.detail == null ? ""
                            : place.detail + "\n")
                        + "https://www.openstreetmap.org/?mlat="
                        + place.lat + "&mlon=" + place.lon
                        + "#map=18/" + place.lat + "/" + place.lon);
                    act.startActivity(Intent.createChooser(intent,
                        "Share " + place.name));
                } catch (Exception e) {
                    screen.err("Sharing could not open.");
                }
            }
        });
        return screen;
    }

    // ================= Guidance =================

    private static void startGuidance(MainActivity act, Place place) {
        Intent intent = new Intent(act, GuidanceService.class);
        intent.setAction(GuidanceService.ACTION_START);
        intent.putExtra("name", place.name);
        intent.putExtra("lat", place.lat);
        intent.putExtra("lon", place.lon);
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                act.startForegroundService(intent);
            } else {
                act.startService(intent);
            }
        } catch (Exception e) {
            guidanceStatus = "Guidance could not start.";
        }
    }

    private static Ui.Screen guidanceScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act,
            guiding ? "Guidance to " + targetName : "Guidance");
        final Runnable refresh = new Runnable() {
            public void run() {
                if (act.isCurrent(screen)) {
                    act.replaceCurrentPreservingFocus(
                        guidanceScreen(act));
                }
            }
        };
        uiListener = refresh;
        screen.onHide = new Runnable() {
            public void run() {
                if (uiListener == refresh) uiListener = null;
            }
        };
        if (!guiding) {
            screen.line(guidanceStatus == null
                    || guidanceStatus.isEmpty()
                ? "Guidance is not running. Choose a saved or "
                    + "searched place and tap Guide me there."
                : guidanceStatus);
            return screen;
        }
        screen.line(guidanceStatus);
        screen.hint("Guidance speaks as you walk and continues "
            + "with the screen off. Stop it here or from the "
            + "notification shade.");
        screen.placeStatus();
        screen.button("Speak guidance now", new Ui.Action() {
            public void run() {
                speak(act, guidanceStatus);
                screen.info(guidanceStatus);
            }
        });
        screen.button("Route steps, total " + routeSteps.size()
            + " steps", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return stepsScreen(act);
                    }
                });
            }
        });
        screen.button("Large map view", new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return mapViewScreen(act);
                    }
                });
            }
        });
        screen.button("Recalculate route from here",
            new Ui.Action() {
                public void run() {
                    Intent intent = new Intent(act,
                        GuidanceService.class);
                    intent.setAction(
                        GuidanceService.ACTION_RECALCULATE);
                    act.startService(intent);
                    screen.info("Recalculating route, please wait");
                }
            });
        screen.button("Stop guidance", new Ui.Action() {
            public void run() {
                Intent intent = new Intent(act,
                    GuidanceService.class);
                intent.setAction(GuidanceService.ACTION_STOP);
                act.startService(intent);
            }
        });
        return screen;
    }

    private static Ui.Screen stepsScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Route steps");
        List<Step> steps = routeSteps;
        if (steps.isEmpty()) {
            screen.line("No road route steps. Guidance is using "
                + "straight-line direction, because a walking "
                + "route was not available.");
            return screen;
        }
        final LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        screen.add(box, 4);
        appendSteps(act, screen, box, steps, 0,
            Math.min(PAGE, steps.size()));
        return screen;
    }

    private static void appendSteps(final MainActivity act,
            final Ui.Screen screen, final LinearLayout box,
            final List<Step> steps, int start, final int end) {
        for (int i = start; i < end; i++) {
            Step step = steps.get(i);
            android.widget.TextView tv = Ui.lineText(act,
                "Step " + (i + 1) + ". " + step.instruction
                + (step.distanceMeters > 0
                    ? ", then walk " + distanceWords(
                        step.distanceMeters) : "") + ".");
            LinearLayout.LayoutParams params =
                new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            params.topMargin = Ui.dp(act, 10);
            box.addView(tv, params);
        }
        if (steps.size() > end) {
            final Button[] moreHolder = new Button[1];
            Button more = screen.buttonIn(box,
                "Show more steps. Showing " + end
                + " of total " + steps.size() + " steps", 0,
                new Ui.Action() {
                    public void run() {
                        box.removeView(moreHolder[0]);
                        appendSteps(act, screen, box, steps, end,
                            Math.min(end + PAGE, steps.size()));
                    }
                });
            moreHolder[0] = more;
        }
    }

    // ================= Visual map =================

    private static Ui.Screen mapViewScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Large map");
        final MapView mapView = new MapView(act);
        mapView.setContentDescription(mapSummary());
        mapView.setFocusable(true);
        mapView.setImportantForAccessibility(
            View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        int height = Ui.dp(act, 420);
        screen.add(mapView, 8);
        mapView.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, height));
        screen.hint("Simple high-contrast shape map: thick line "
            + "is the route, big circle is you, ringed circle is "
            + "the target, small dots are saved places. It is "
            + "not a street picture. Swipe to the map for the "
            + "spoken summary.");
        screen.placeStatus();
        screen.button("Zoom in", new Ui.Action() {
            public void run() {
                mapView.zoomIn();
                screen.info("Zoomed in. " + mapSummary());
            }
        });
        screen.button("Zoom out", new Ui.Action() {
            public void run() {
                mapView.zoomOut();
                screen.info("Zoomed out. " + mapSummary());
            }
        });
        screen.button(mapView.centreOnMe
            ? "Show whole route" : "Centre on me",
            new Ui.Action() {
                public void run() {
                    mapView.centreOnMe = !mapView.centreOnMe;
                    mapView.invalidate();
                    act.replaceCurrentPreservingFocus(
                        mapViewScreen(act));
                }
            });
        screen.button("Speak map summary", new Ui.Action() {
            public void run() {
                String summary = mapSummary();
                screen.info(summary);
                speak(act, summary);
            }
        });
        if (hasLocationPermission(act)) {
            currentLocation(act, new LocationCallback() {
                public void onLocation(Location location,
                        String error) {
                    if (location != null && act.isCurrent(screen)) {
                        mapView.invalidate();
                        mapView.setContentDescription(mapSummary());
                    }
                }
            });
        }
        return screen;
    }

    private static String mapSummary() {
        if (lastLocation == null) {
            return "Map. Your position is not known yet. Open "
                + "Where am I first, outdoors if possible.";
        }
        StringBuilder words = new StringBuilder("Map. You are "
            + "the big circle");
        if (targetName != null) {
            words.append(". ").append(targetName).append(" is ")
                .append(directionWords(lastLocation, targetLat,
                    targetLon, true));
        }
        if (guiding) words.append(". ").append(guidanceStatus);
        words.append(". North is up.");
        return words.toString();
    }

    /** Large high-contrast schematic map. */
    static final class MapView extends View {
        boolean centreOnMe = true;
        private double spanMeters = 600;
        // Reused across draws: onDraw must not allocate.
        private final Paint paint =
            new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] pointA = new float[2];
        private final float[] pointB = new float[2];
        private static final float[] RINGS =
            {100, 250, 500, 1000};

        MapView(Context ctx) { super(ctx); }

        void zoomIn() {
            spanMeters = Math.max(80, spanMeters / 1.6);
            invalidate();
        }

        void zoomOut() {
            spanMeters = Math.min(20000, spanMeters * 1.6);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth();
            int h = getHeight();
            paint.reset();
            paint.setAntiAlias(true);
            paint.setColor(Color.BLACK);
            canvas.drawRect(0, 0, w, h, paint);
            double centreLat;
            double centreLon;
            if (centreOnMe && lastLocation != null) {
                centreLat = lastLocation.getLatitude();
                centreLon = lastLocation.getLongitude();
            } else if (targetName != null && lastLocation != null) {
                centreLat = (lastLocation.getLatitude()
                    + targetLat) / 2;
                centreLon = (lastLocation.getLongitude()
                    + targetLon) / 2;
            } else if (lastLocation != null) {
                centreLat = lastLocation.getLatitude();
                centreLon = lastLocation.getLongitude();
            } else {
                paint.setColor(Color.WHITE);
                paint.setTextSize(48);
                paint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText("Position not known yet",
                    w / 2f, h / 2f, paint);
                return;
            }
            double metersPerPixel = spanMeters / Math.max(1, w);
            // Distance rings.
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(3);
            paint.setColor(Color.rgb(90, 90, 90));
            paint.setTextSize(36);
            paint.setTextAlign(Paint.Align.LEFT);
            for (float ring : RINGS) {
                float radius = (float) (ring / metersPerPixel);
                if (radius < 40 || radius > Math.max(w, h)) continue;
                canvas.drawCircle(w / 2f, h / 2f, radius, paint);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.rgb(200, 200, 200));
                canvas.drawText(distanceWords(ring),
                    w / 2f + 8, h / 2f - radius + 40, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setColor(Color.rgb(90, 90, 90));
            }
            // Route line, thick yellow.
            List<double[]> line = routeLine;
            if (line.size() > 1) {
                paint.setColor(Color.YELLOW);
                paint.setStrokeWidth(14);
                paint.setStrokeCap(Paint.Cap.ROUND);
                project(line.get(0)[0], line.get(0)[1],
                    centreLat, centreLon, metersPerPixel, w, h,
                    pointA);
                for (int i = 1; i < line.size(); i++) {
                    project(line.get(i)[0], line.get(i)[1],
                        centreLat, centreLon, metersPerPixel, w,
                        h, pointB);
                    canvas.drawLine(pointA[0], pointA[1],
                        pointB[0], pointB[1], paint);
                    pointA[0] = pointB[0];
                    pointA[1] = pointB[1];
                }
            }
            // Saved places, white dots with names.
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(40);
            for (Place place : savedPlaces(getContext())) {
                project(place.lat, place.lon, centreLat,
                    centreLon, metersPerPixel, w, h, pointA);
                if (pointA[0] < -50 || pointA[0] > w + 50
                        || pointA[1] < -50 || pointA[1] > h + 50) {
                    continue;
                }
                paint.setColor(Color.WHITE);
                canvas.drawCircle(pointA[0], pointA[1], 14, paint);
                canvas.drawText(place.name, pointA[0] + 20,
                    pointA[1] + 12, paint);
            }
            // Target, ringed green circle with name.
            if (targetName != null) {
                project(targetLat, targetLon, centreLat,
                    centreLon, metersPerPixel, w, h, pointA);
                paint.setColor(Color.rgb(0, 255, 120));
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(12);
                canvas.drawCircle(pointA[0], pointA[1], 34, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(pointA[0], pointA[1], 12, paint);
                paint.setTextSize(46);
                canvas.drawText(targetName, pointA[0] + 44,
                    pointA[1] + 14, paint);
            }
            // Own position, big cyan circle + heading wedge.
            if (lastLocation != null) {
                project(lastLocation.getLatitude(),
                    lastLocation.getLongitude(), centreLat,
                    centreLon, metersPerPixel, w, h, pointA);
                if (headingDegrees >= 0) {
                    double rad = Math.toRadians(headingDegrees);
                    float tipX = pointA[0]
                        + (float) (Math.sin(rad) * 90);
                    float tipY = pointA[1]
                        - (float) (Math.cos(rad) * 90);
                    paint.setColor(Color.CYAN);
                    paint.setStrokeWidth(16);
                    paint.setStyle(Paint.Style.STROKE);
                    canvas.drawLine(pointA[0], pointA[1], tipX,
                        tipY, paint);
                }
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Color.CYAN);
                canvas.drawCircle(pointA[0], pointA[1], 30, paint);
                paint.setColor(Color.BLACK);
                canvas.drawCircle(pointA[0], pointA[1], 14, paint);
                paint.setColor(Color.WHITE);
                paint.setTextSize(46);
                canvas.drawText("You", pointA[0] + 40,
                    pointA[1] + 14, paint);
            }
            // North arrow.
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(10);
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawLine(w - 70, 130, w - 70, 50, paint);
            canvas.drawLine(w - 70, 50, w - 95, 85, paint);
            canvas.drawLine(w - 70, 50, w - 45, 85, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setTextSize(52);
            paint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("N", w - 70, 190, paint);
        }

        private void project(double lat, double lon,
                double centreLat, double centreLon,
                double metersPerPixel, int w, int h, float[] out) {
            double northMeters = (lat - centreLat) * 111320.0;
            double eastMeters = (lon - centreLon) * 111320.0
                * Math.cos(Math.toRadians(centreLat));
            out[0] = (float) (w / 2
                + eastMeters / metersPerPixel);
            out[1] = (float) (h / 2
                - northMeters / metersPerPixel);
        }
    }

    // ================= Settings =================

    private static Ui.Screen settingsScreen(final MainActivity act) {
        final Ui.Screen screen = new Ui.Screen(act, "Map settings");
        screen.subheading("Voice");
        boolean voice = prefs(act).getBoolean("voice_on", true);
        screen.button("Spoken guidance voice, "
            + (voice ? "on" : "off") + ". Tap to turn "
            + (voice ? "off" : "on"), new Ui.Action() {
            public void run() {
                boolean now = !prefs(act).getBoolean("voice_on",
                    true);
                prefs(act).edit().putBoolean("voice_on", now)
                    .apply();
                act.replaceCurrentPreservingFocus(
                    settingsScreen(act));
                act.announceCurrent("Map voice is "
                    + (now ? "on." : "off. Guidance still shows "
                        + "on screen and in the shade."));
            }
        });
        screen.button("Voice speed. Now, "
            + rateWords(prefs(act).getString("voice_rate",
                "normal")), new Ui.Action() {
            public void run() {
                act.navShow(new Ui.Factory() {
                    public Ui.Screen create() {
                        return choiceScreen(act, "Voice speed",
                            "voice_rate",
                            new String[][]{{"slow", "Slow"},
                                {"normal", "Normal"},
                                {"fast", "Fast"}}, "normal");
                    }
                });
            }
        });
        screen.button("Test map voice", new Ui.Action() {
            public void run() {
                speak(act, "BCW Map voice test. Guidance will "
                    + "speak in this phone voice.");
                screen.info("Speaking voice test. If you heard "
                    + "nothing, check the phone text-to-speech "
                    + "voice in phone settings.");
            }
        });
        screen.button("Phone text-to-speech settings",
            new Ui.Action() {
                public void run() {
                    try {
                        act.startActivity(new Intent(
                            "com.android.settings.TTS_SETTINGS"));
                    } catch (Exception e) {
                        screen.err("Text-to-speech settings could "
                            + "not open. Find them in phone "
                            + "Settings, Accessibility.");
                    }
                }
            });
        screen.subheading("Guidance");
        screen.button("Speak distance every. Now, "
            + prefs(act).getInt("announce_every", 50) + " metres",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return choiceScreen(act,
                                "Speak distance every",
                                "announce_every",
                                new String[][]{{"25", "25 metres"},
                                    {"50", "50 metres"},
                                    {"100", "100 metres"},
                                    {"200", "200 metres"}}, "50");
                        }
                    });
                }
            });
        boolean clock = prefs(act).getBoolean("clock_on", true);
        screen.button("Clock directions, like 2 o'clock, "
            + (clock ? "on" : "off") + ". Tap to turn "
            + (clock ? "off" : "on"), new Ui.Action() {
            public void run() {
                boolean now = !prefs(act).getBoolean("clock_on",
                    true);
                prefs(act).edit().putBoolean("clock_on", now)
                    .apply();
                act.replaceCurrentPreservingFocus(
                    settingsScreen(act));
                act.announceCurrent("Clock directions are "
                    + (now ? "on." : "off. Compass directions "
                        + "are still spoken."));
            }
        });
        screen.button("Off-route warning distance. Now, "
            + prefs(act).getInt("off_route", 40) + " metres",
            new Ui.Action() {
                public void run() {
                    act.navShow(new Ui.Factory() {
                        public Ui.Screen create() {
                            return choiceScreen(act,
                                "Off-route warning distance",
                                "off_route",
                                new String[][]{{"25", "25 metres"},
                                    {"40", "40 metres"},
                                    {"60", "60 metres"}}, "40");
                        }
                    });
                }
            });
        screen.subheading("Location");
        screen.button("Phone location settings", new Ui.Action() {
            public void run() {
                try {
                    act.startActivity(new Intent(
                        Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                } catch (Exception e) {
                    screen.err("Location settings could not open.");
                }
            }
        });
        screen.hint("For the best guidance, keep Location on and "
            + "choose precise location for BCW. Outdoors, GPS is "
            + "usually accurate to 5 to 15 metres.");
        return screen;
    }

    private static String rateWords(String rate) {
        if ("slow".equals(rate)) return "slow";
        if ("fast".equals(rate)) return "fast";
        return "normal";
    }

    private static Ui.Screen choiceScreen(final MainActivity act,
            final String title, final String key,
            final String[][] choices, String defaultValue) {
        final Ui.Screen screen = new Ui.Screen(act, title);
        String current = prefs(act).getString(key, null);
        if (current == null) {
            int intValue = prefs(act).getInt(key, -1);
            current = intValue >= 0 ? String.valueOf(intValue)
                : defaultValue;
        }
        for (final String[] choice : choices) {
            boolean selected = choice[0].equals(current);
            screen.button(choice[1] + (selected ? ", selected" : ""),
                new Ui.Action() {
                    public void run() {
                        SharedPreferences.Editor editor =
                            prefs(act).edit();
                        try {
                            editor.putInt(key,
                                Integer.parseInt(choice[0]));
                        } catch (NumberFormatException e) {
                            editor.putString(key, choice[0]);
                        }
                        editor.apply();
                        act.replaceCurrentPreservingFocus(
                            choiceScreen(act, title, key, choices,
                                choice[0]));
                        act.announceCurrent(title + " set to "
                            + choice[1] + ".");
                    }
                });
        }
        return screen;
    }

    private static Ui.Screen limitsScreen(final MainActivity act) {
        Ui.Screen screen = new Ui.Screen(act, "Map limits");
        screen.line("GPS position is usually 5 to 15 metres off, "
            + "and worse indoors, in narrow streets, or under "
            + "trees. Guidance can therefore say you have "
            + "arrived a few steps early or late. Use your cane, "
            + "hearing and care at roads as always; the map is "
            + "an aid, not a replacement.");
        screen.line("Place search and road routes come from "
            + "OpenStreetMap, free map data made by people. In "
            + "small towns and villages some places, paths and "
            + "road names may be missing or old. Your own saved "
            + "places are exact where you saved them and work "
            + "without internet.");
        screen.line("Search, address lookup and road routing need "
            + "internet. Without internet, guidance to a saved "
            + "place still speaks distance and direction in a "
            + "straight line, and says that is what it is doing.");
        screen.line("Clock directions use the phone compass. "
            + "Hold the phone flat and pointing the way you walk. "
            + "Near metal, speakers or magnetic covers the "
            + "compass can be wrong; compass direction, like "
            + "north-east, is spoken too.");
        screen.line("The large map is a simple high-contrast "
            + "shape: route line, your position, target and "
            + "saved places. It is not a detailed street "
            + "picture, so it stays readable at a glance.");
        return screen;
    }

    // ================= Speech =================

    private static TextToSpeech tts;
    private static boolean ttsReady;
    private static String pendingSpeech;

    static void speak(final Context ctx, final String text) {
        if (text == null || text.isEmpty()) return;
        if (!prefs(ctx).getBoolean("voice_on", true)) return;
        MAIN_HANDLER.post(new Runnable() {
            public void run() {
                if (tts == null) {
                    pendingSpeech = text;
                    tts = new TextToSpeech(ctx.getApplicationContext(),
                        new TextToSpeech.OnInitListener() {
                            public void onInit(int status) {
                                ttsReady = status
                                    == TextToSpeech.SUCCESS;
                                if (ttsReady) {
                                    // The phone's own chosen voice
                                    // and language, not BCW's.
                                    try {
                                        tts.setLanguage(Locale
                                            .getDefault());
                                    } catch (Exception ignored) {}
                                    if (pendingSpeech != null) {
                                        speakNow(ctx, pendingSpeech);
                                        pendingSpeech = null;
                                    }
                                }
                            }
                        });
                    return;
                }
                if (ttsReady) speakNow(ctx, text);
                else pendingSpeech = text;
            }
        });
    }

    private static void speakNow(Context ctx, String text) {
        String rate = prefs(ctx).getString("voice_rate", "normal");
        float speed = "slow".equals(rate) ? 0.8f
            : "fast".equals(rate) ? 1.25f : 1.0f;
        try {
            tts.setSpeechRate(speed);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null,
                "bcw-map");
        } catch (Exception ignored) {}
    }

    // ================= Guidance service =================

    public static class GuidanceService extends Service
            implements LocationListener, SensorEventListener {
        static final String ACTION_START = "bcw.map.START";
        static final String ACTION_STOP = "bcw.map.STOP";
        static final String ACTION_RECALCULATE = "bcw.map.RECALC";
        private static final String CHANNEL = "bcw_map_guidance";
        private static final int NOTIFICATION_ID = 47141;

        private LocationManager locationManager;
        private SensorManager sensorManager;
        private int stepIndex;
        private boolean routeReady;
        private boolean offRoute;
        private boolean arrived;
        private Location lastAnnounceLocation;
        private int lastTurnWarningStep = -1;
        private int lastTurnWarningBand = -1;
        private long lastSilentNotifyMs;
        private final float[] rotationMatrix = new float[9];
        private final float[] orientation = new float[3];

        @Override public IBinder onBind(Intent intent) {
            return null;
        }

        @Override public int onStartCommand(Intent intent,
                int flags, int startId) {
            String action = intent == null ? null : intent.getAction();
            if (ACTION_STOP.equals(action)) {
                stopGuidance("Guidance stopped.");
                return START_NOT_STICKY;
            }
            if (ACTION_RECALCULATE.equals(action) && guiding) {
                fetchRouteAsync();
                return START_STICKY;
            }
            if (ACTION_START.equals(action)) {
                targetName = intent.getStringExtra("name");
                targetLat = intent.getDoubleExtra("lat", 0);
                targetLon = intent.getDoubleExtra("lon", 0);
                guiding = true;
                arrived = false;
                offRoute = false;
                routeReady = false;
                stepIndex = 0;
                lastAnnounceLocation = null;
                lastTurnWarningStep = -1;
                guidanceStatus = "Starting guidance to "
                    + targetName + ". Finding GPS and route, "
                    + "please wait.";
                showNotification();
                startSensors();
                fetchRouteAsync();
                notifyUi();
            }
            return START_STICKY;
        }

        private void startSensors() {
            locationManager = (LocationManager)
                getSystemService(Context.LOCATION_SERVICE);
            try {
                if (locationManager.isProviderEnabled(
                        LocationManager.GPS_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER, 2000, 3, this,
                        Looper.getMainLooper());
                }
                if (locationManager.isProviderEnabled(
                        LocationManager.NETWORK_PROVIDER)) {
                    locationManager.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER, 5000, 5,
                        this, Looper.getMainLooper());
                }
            } catch (Exception ignored) {}
            sensorManager = (SensorManager)
                getSystemService(Context.SENSOR_SERVICE);
            Sensor rotation = sensorManager == null ? null
                : sensorManager.getDefaultSensor(
                    Sensor.TYPE_ROTATION_VECTOR);
            if (rotation != null) {
                // Heading only feeds clock directions; normal
                // rate is plenty and wakes the main thread far
                // less while the member swipes.
                sensorManager.registerListener(this, rotation,
                    SensorManager.SENSOR_DELAY_NORMAL);
            }
        }

        private void fetchRouteAsync() {
            currentLocation(this, new LocationCallback() {
                public void onLocation(final Location location,
                        String error) {
                    if (location == null) {
                        guidanceStatus = "Guidance to " + targetName
                            + ". " + error;
                        speak(GuidanceService.this, guidanceStatus);
                        showNotification();
                        notifyUi();
                        return;
                    }
                    new Thread(new Runnable() {
                        public void run() {
                            boolean ok = true;
                            try {
                                fetchRoute(location, targetLat,
                                    targetLon);
                            } catch (Exception e) {
                                ok = false;
                                routeLine = Collections
                                    .emptyList();
                                routeSteps = Collections
                                    .emptyList();
                            }
                            routeReady = ok;
                            stepIndex = 0;
                            lastTurnWarningStep = -1;
                            String words = ok
                                ? "Walking route to " + targetName
                                    + " ready. " + statusFor(
                                        location)
                                : "No road route available, so "
                                    + "guidance is straight-line "
                                    + "direction to " + targetName
                                    + ". " + statusFor(location);
                            guidanceStatus = words;
                            speak(GuidanceService.this, words);
                            showNotification();
                            notifyUi();
                        }
                    }, "bcw-map-route").start();
                }
            });
        }

        private String statusFor(Location location) {
            boolean clock = prefs(this).getBoolean("clock_on", true);
            String words = targetName + " is "
                + directionWords(location, targetLat, targetLon,
                    clock) + ".";
            List<Step> steps = routeSteps;
            if (routeReady && stepIndex < steps.size()) {
                Step step = steps.get(stepIndex);
                double toStep = distanceMeters(
                    location.getLatitude(), location.getLongitude(),
                    step.lat, step.lon);
                words += " Next, " + step.instruction + ", in "
                    + distanceWords(toStep) + ".";
            }
            return words;
        }

        @Override public void onLocationChanged(Location location) {
            if (!guiding) return;
            lastLocation = location;
            if (location.hasBearing() && location.getSpeed() > 0.8f
                    && headingDegrees < 0) {
                headingDegrees = location.getBearing();
            }
            double toTarget = distanceMeters(location.getLatitude(),
                location.getLongitude(), targetLat, targetLon);
            if (!arrived && toTarget <= 25) {
                arrived = true;
                guidanceStatus = "You have arrived at " + targetName
                    + ". GPS may be a few metres off, so the exact "
                    + "door or gate may be a few steps away.";
                speak(this, guidanceStatus);
                showNotification();
                notifyUi();
                stopGuidance(guidanceStatus);
                return;
            }
            List<Step> steps = routeSteps;
            // Advance past reached manoeuvre points.
            while (routeReady && stepIndex < steps.size() - 1
                    && distanceMeters(location.getLatitude(),
                        location.getLongitude(),
                        steps.get(stepIndex).lat,
                        steps.get(stepIndex).lon) < 20) {
                stepIndex++;
                lastTurnWarningStep = -1;
                String words = steps.get(stepIndex).instruction
                    + " now. " + statusFor(location);
                guidanceStatus = words;
                speak(this, words);
                showNotification();
                notifyUi();
                lastAnnounceLocation = location;
                return;
            }
            // Off-route check against the route line.
            if (routeReady) {
                double[] nearest = nearestOnRoute(location);
                int threshold = prefs(this).getInt("off_route", 40);
                if (nearest != null && nearest[0] > threshold
                        && !offRoute) {
                    offRoute = true;
                    boolean clock = prefs(this).getBoolean(
                        "clock_on", true);
                    String words = "Off route. You are "
                        + distanceWords(nearest[0])
                        + " from the route. The route is "
                        + directionWords(location, nearest[1],
                            nearest[2], clock)
                        + ". Walk back towards it, or recalculate "
                        + "the route in BCW Map.";
                    guidanceStatus = words;
                    speak(this, words);
                    showNotification();
                    notifyUi();
                    lastAnnounceLocation = location;
                    return;
                }
                if (offRoute && nearest != null
                        && nearest[0] < threshold - 10) {
                    offRoute = false;
                    String words = "Back on route. "
                        + statusFor(location);
                    guidanceStatus = words;
                    speak(this, words);
                    showNotification();
                    notifyUi();
                    lastAnnounceLocation = location;
                    return;
                }
            }
            // Turn warnings at distance bands.
            if (routeReady && stepIndex < steps.size()) {
                Step step = steps.get(stepIndex);
                double toStep = distanceMeters(
                    location.getLatitude(), location.getLongitude(),
                    step.lat, step.lon);
                int band = toStep <= 25 ? 25 : toStep <= 60 ? 60
                    : toStep <= 120 ? 120 : toStep <= 220 ? 220 : -1;
                if (band > 0 && (stepIndex != lastTurnWarningStep
                        || band != lastTurnWarningBand)) {
                    lastTurnWarningStep = stepIndex;
                    lastTurnWarningBand = band;
                    String words = "In " + distanceWords(toStep)
                        + ", " + lowerFirst(step.instruction)
                        + ". " + targetName + " is "
                        + distanceWords(toTarget) + " away.";
                    guidanceStatus = words;
                    speak(this, words);
                    showNotification();
                    notifyUi();
                    lastAnnounceLocation = location;
                    return;
                }
            }
            // Periodic distance announcements.
            int every = prefs(this).getInt("announce_every", 50);
            if (lastAnnounceLocation == null
                    || location.distanceTo(lastAnnounceLocation)
                        >= every) {
                lastAnnounceLocation = location;
                guidanceStatus = statusFor(location);
                speak(this, guidanceStatus);
                showNotification();
                notifyUi();
            } else {
                guidanceStatus = statusFor(location);
                long now = SystemClock.elapsedRealtime();
                if (now - lastSilentNotifyMs >= 10000) {
                    lastSilentNotifyMs = now;
                    notifyUi();
                }
            }
        }

        private String lowerFirst(String text) {
            if (text == null || text.isEmpty()) return text;
            return Character.toLowerCase(text.charAt(0))
                + text.substring(1);
        }

        /** {distance, lat, lon} of the nearest route point. */
        private double[] nearestOnRoute(Location location) {
            List<double[]> line = routeLine;
            if (line.size() < 2) return null;
            double best = Double.MAX_VALUE;
            double bestLat = line.get(0)[0];
            double bestLon = line.get(0)[1];
            double cosLat = Math.cos(Math.toRadians(
                location.getLatitude()));
            for (int i = 0; i < line.size() - 1; i++) {
                double ax = (line.get(i)[1]
                    - location.getLongitude()) * 111320 * cosLat;
                double ay = (line.get(i)[0]
                    - location.getLatitude()) * 111320;
                double bx = (line.get(i + 1)[1]
                    - location.getLongitude()) * 111320 * cosLat;
                double by = (line.get(i + 1)[0]
                    - location.getLatitude()) * 111320;
                double dx = bx - ax;
                double dy = by - ay;
                double lengthSq = dx * dx + dy * dy;
                double t = lengthSq == 0 ? 0
                    : Math.max(0, Math.min(1,
                        -(ax * dx + ay * dy) / lengthSq));
                double px = ax + t * dx;
                double py = ay + t * dy;
                double distance = Math.sqrt(px * px + py * py);
                if (distance < best) {
                    best = distance;
                    bestLat = location.getLatitude() + py / 111320;
                    bestLon = location.getLongitude()
                        + px / (111320 * cosLat);
                }
            }
            return new double[]{best, bestLat, bestLon};
        }

        private void stopGuidance(String message) {
            guiding = false;
            guidanceStatus = message;
            if (locationManager != null) {
                try { locationManager.removeUpdates(this); }
                catch (Exception ignored) {}
            }
            if (sensorManager != null) {
                sensorManager.unregisterListener(this);
            }
            stopForeground(true);
            stopSelf();
            notifyUi();
        }

        private void showNotification() {
            NotificationManager nm = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel channel = new NotificationChannel(
                    CHANNEL, "Map guidance",
                    NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("Shown while BCW Map is "
                    + "guiding you, with a Stop guidance button.");
                nm.createNotificationChannel(channel);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            Intent stop = new Intent(this, GuidanceService.class);
            stop.setAction(ACTION_STOP);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
            builder.setContentTitle("Guiding to " + targetName)
                .setContentText(guidanceStatus)
                .setStyle(new Notification.BigTextStyle()
                    .bigText(guidanceStatus))
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(PendingIntent.getActivity(
                    this, 0, open, piFlags))
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                    "Stop guidance",
                    PendingIntent.getService(this, 1, stop, piFlags));
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, builder.build(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
                } else {
                    startForeground(NOTIFICATION_ID, builder.build());
                }
            } catch (Exception e) {
                try {
                    startForeground(NOTIFICATION_ID, builder.build());
                } catch (Exception ignored) {}
            }
        }

        @Override public void onSensorChanged(SensorEvent event) {
            if (event.sensor.getType()
                    != Sensor.TYPE_ROTATION_VECTOR) {
                return;
            }
            SensorManager.getRotationMatrixFromVector(
                rotationMatrix, event.values);
            SensorManager.getOrientation(rotationMatrix,
                orientation);
            float heading = (float) Math.toDegrees(orientation[0]);
            headingDegrees = heading < 0 ? heading + 360 : heading;
        }

        @Override public void onAccuracyChanged(Sensor sensor,
                int accuracy) {}

        @Override public void onStatusChanged(String provider,
                int status, Bundle extras) {}

        @Override public void onProviderEnabled(String provider) {}

        @Override public void onProviderDisabled(String provider) {
            if (guiding) {
                guidanceStatus = "Location was turned off, so "
                    + "guidance cannot follow you. Turn Location "
                    + "back on in phone settings.";
                speak(this, guidanceStatus);
                showNotification();
                notifyUi();
            }
        }

        @Override public void onDestroy() {
            if (locationManager != null) {
                try { locationManager.removeUpdates(this); }
                catch (Exception ignored) {}
            }
            if (sensorManager != null) {
                sensorManager.unregisterListener(this);
            }
            guiding = false;
            super.onDestroy();
        }
    }
}
