package com.locationlab.android;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

final class RandomArea {
    static final int MAX_METERS = 10_000;
    static final int MAX_VERTICES = 80;
    private static final double EARTH = 6371008.8;
    private static final double EPS = 1e-6;
    private static final Random SYSTEM_RANDOM = new SecureRandom();

    private RandomArea() {}

    static Random generator(String seed) {
        return seed.isEmpty() ? SYSTEM_RANDOM : new Random(Long.parseLong(seed));
    }

    static Geo.Point circle(Geo.Point center, int meters, Random random) {
        if (meters < 1 || meters > MAX_METERS) throw new IllegalArgumentException("半径须为 1–10000 米");
        double heading = 2 * Math.PI * random.nextDouble();
        double radius = meters * Math.sqrt(random.nextDouble());
        return Geo.shift(center, radius * Math.sin(heading), radius * Math.cos(heading));
    }

    record XY(double x, double y) {}
    record Triangle(XY a, XY b, XY c, double area) {}

    static final class Polygon {
        private final double origin;
        private final List<Triangle> triangles = new ArrayList<>();
        private double area;

        Polygon(List<Geo.Point> points) {
            if (points.size() < 3 || points.size() > MAX_VERTICES) throw new IllegalArgumentException("请添加 3–80 个顶点");
            origin = points.get(0).lon();
            List<XY> vertices = new ArrayList<>();
            for (Geo.Point p : points) {
                XY q = project(p);
                if (vertices.stream().anyMatch(old -> Math.hypot(old.x - q.x, old.y - q.y) < .10)) {
                    throw new IllegalArgumentException("区域顶点过近或重复");
                }
                vertices.add(q);
            }
            for (int i = 0, size = vertices.size(); i < size; i++) {
                for (int j = i + 2; j < size; j++) {
                    if (i == 0 && j == size - 1) continue;
                    if (overlap(vertices.get(i), vertices.get((i + 1) % size), vertices.get(j), vertices.get((j + 1) % size))) {
                        throw new IllegalArgumentException("区域边界有交叉");
                    }
                }
            }
            double signed = 0;
            XY zero = vertices.get(0);
            for (int i = 1; i < vertices.size() - 1; i++) signed += cross(zero, vertices.get(i), vertices.get(i + 1));
            if (Math.abs(signed) < 2) throw new IllegalArgumentException("区域面积不足 1 平方米");
            if (signed < 0) Collections.reverse(vertices);
            triangulate(vertices);
        }

        private XY project(Geo.Point point) {
            double relative = (point.lon() - origin + 540) % 360 - 180;
            return new XY(Math.toRadians(relative) * EARTH, Math.sin(Math.toRadians(point.lat())) * EARTH);
        }

        private Geo.Point point(double x, double y) {
            return new Geo.Point(Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, y / EARTH)))),
                    (origin + Math.toDegrees(x / EARTH) + 540) % 360 - 180);
        }

        private void triangulate(List<XY> vertices) {
            while (vertices.size() >= 3) {
                int size = vertices.size();
                boolean clipped = false;
                for (int i = 0; i < size; i++) {
                    XY a = vertices.get((i + size - 1) % size), b = vertices.get(i), c = vertices.get((i + 1) % size);
                    double twice = cross(a, b, c);
                    if (Math.abs(twice) < EPS && within(a, c, b)) {
                        vertices.remove(i);
                        clipped = true;
                        break;
                    }
                    if (twice <= EPS || vertices.stream().anyMatch(p -> p != a && p != b && p != c && inside(a, b, c, p))) continue;
                    area += twice / 2;
                    triangles.add(new Triangle(a, b, c, area));
                    vertices.remove(i);
                    clipped = true;
                    break;
                }
                if (!clipped) throw new IllegalArgumentException("区域边界无效，请调整顶点");
            }
            if (triangles.isEmpty()) throw new IllegalArgumentException("区域面积不足");
        }

        Geo.Point sample(Random random) {
            double weight = random.nextDouble() * area;
            Triangle t = triangles.get(triangles.size() - 1);
            for (Triangle next : triangles) {
                if (weight < next.area) { t = next; break; }
            }
            double u = Math.sqrt(random.nextDouble()), v = random.nextDouble();
            return point((1-u)*t.a.x + u*(1-v)*t.b.x + u*v*t.c.x,
                    (1-u)*t.a.y + u*(1-v)*t.b.y + u*v*t.c.y);
        }

        boolean contains(Geo.Point point) {
            XY p = project(point);
            return triangles.stream().anyMatch(t -> inside(t.a, t.b, t.c, p));
        }

        private static boolean inside(XY a, XY b, XY c, XY p) {
            return cross(a, b, p) >= -EPS && cross(b, c, p) >= -EPS && cross(c, a, p) >= -EPS;
        }

        private static boolean overlap(XY a, XY b, XY c, XY d) {
            double ac = cross(a,b,c), ad = cross(a,b,d), ca = cross(c,d,a), cb = cross(c,d,b);
            return (ac > EPS && ad < -EPS || ac < -EPS && ad > EPS)
                    && (ca > EPS && cb < -EPS || ca < -EPS && cb > EPS)
                    || Math.abs(ac) <= EPS && within(a,b,c) || Math.abs(ad) <= EPS && within(a,b,d)
                    || Math.abs(ca) <= EPS && within(c,d,a) || Math.abs(cb) <= EPS && within(c,d,b);
        }

        private static boolean within(XY a, XY b, XY p) {
            return p.x >= Math.min(a.x,b.x)-EPS && p.x <= Math.max(a.x,b.x)+EPS
                    && p.y >= Math.min(a.y,b.y)-EPS && p.y <= Math.max(a.y,b.y)+EPS;
        }

        private static double cross(XY a, XY b, XY p) {
            return (b.x-a.x)*(p.y-a.y) - (b.y-a.y)*(p.x-a.x);
        }
    }
}
