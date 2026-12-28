package se.sandr.killcam;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import se.sandr.killcam.ReplayMesh.Texture;
import static se.sandr.killcam.ReplayMotion.ANGLE;
import static se.sandr.killcam.ReplayMotion.mix;

final class ReplayRaster {
  static final int WIDTH = ReplayWindow.WIDTH, HEIGHT = ReplayWindow.HEIGHT;
  static final float FOCAL = 595 * 1.5f;
  static final double DEFAULT_BRIGHTNESS = .8;
  private static final float NEAR = 48;
  private static final int MAX_TRANSLUCENT_FACES = 16_384;
  private static final float[][] NO_PROJECTED_VERTICES = new float[0][];
  int width=WIDTH,height=HEIGHT;
  final ReplayResolution resolution;
  final ReplayScale output;
  final ReplayHits hits = new ReplayHits();
  final ReplayDecoration.Placement overheads = new ReplayDecoration.Placement(ReplayCrowd.PLAYER_LIMIT + 2);
  private float worldScale = 1;
  private float spriteScale = 1;
  boolean fixedWorld, partnerIcons;
  enum Pass { SINGLE, COMPANION, FOCUS }
  Pass pass = Pass.SINGLE;
  boolean alternate;
  final AtomicInteger pendingClockCommands;
  final int[] rgb;
  ReplayTargets targets;
  private final float[] depth;
  private final int[] palette = new int[256];
  private final int[] faceColors = new int[3];
  private final float[] a = new float[6], b = new float[6], c = new float[6];
  private final float[][] groundFace = {a, b, c};
  private float[] blockDepth = new float[0];
  private final TranslucentFace[] translucent = new TranslucentFace[MAX_TRANSLUCENT_FACES];
  private int faceCount;
  private boolean overflow, translucentPass;
  private float[][] projected = NO_PROJECTED_VERTICES;
  final ByteBuffer header = ByteBuffer.allocate(12);
  private double brightness = Double.NaN;
  int textureTime;
  private final float[][] blendedUv = new float[3][2];
  private float focusX, focusY, eyeHeight, sy, cy, sp, cp, distance;
  float povFocal=FOCAL, povCenterX=WIDTH*.5f, povCenterY=HEIGHT*.5f;
  private float depthScale = 1;

  private static final class TranslucentFace {
    final float[] a = new float[3], b = new float[3], c = new float[3];
    final int[] colors = new int[3];
    Texture texture;
    float[][] uv;
    int transparency;
    float scale;
    byte actor;

    void set(float[] a, float[] b, float[] c, int[] colors, Texture texture,
        float[][] uv, int transparency) {
      System.arraycopy(a, 0, this.a, 0, 3);
      System.arraycopy(b, 0, this.b, 0, 3);
      System.arraycopy(c, 0, this.c, 0, 3);
      System.arraycopy(colors, 0, this.colors, 0, 3);
      this.texture = texture;
      this.uv = uv;
      this.transparency = transparency;
    }

    double reciprocalDepth() { return (a[2] + b[2] + c[2]) * scale; }
  }

  ReplayRaster(){this(null);}
  ReplayRaster(PovTrack tape) { this(tape, false); }
  ReplayRaster(PovTrack tape, boolean interactive) {
    this(capacity(tape, interactive), interactive ? new ReplayResolution() : null, new AtomicInteger());
  }

  static int capacity(PovTrack tape, boolean interactive) {
    int capacity = PovProjection.capacity(tape);
    return interactive ? Math.max(capacity, ReplayResolution.MAX_DETAIL) : capacity;
  }

  ReplayRaster(int capacity, ReplayResolution resolution, AtomicInteger commands) {
    this.resolution = resolution;
    output = resolution != null ? new ReplayScale() : null;
    pendingClockCommands = commands;
    rgb=new int[capacity];depth=new float[capacity];targets=new ReplayTargets(capacity);
    setBrightness(DEFAULT_BRIGHTNESS);
  }

  void sizeFor(int[] cam){
    width=WIDTH;height=HEIGHT;
    worldScale=1;
    fixedWorld=resolution != null ? PovProjection.fixed(cam) : PovProjection.expanded(cam);
    targets.fixedBottom = PovProjection.fixedBottom(cam);
    boolean resizable=PovProjection.resizable(cam);
    if (resolution != null) {
      int w = fixedWorld ? ReplayResolution.FIXED_W : resizable ? cam[10] : WIDTH;
      int h = fixedWorld ? targets.fixedBottom : resizable ? cam[11] : HEIGHT;
      width = resolution.width(w, h, fixedWorld ? PovProjection.FIXED_WIDTH : w, rgb.length, resizable);
      height = Math.max(1, (int) Math.round((double)width*h/w));
      worldScale = width/(float)w;
    } else if (fixedWorld) {
      width = ReplayResolution.FIXED_W;
      height = targets.fixedBottom;
    } else if(resizable){
      double scale=Math.min(1,Math.sqrt(rgb.length/((double)cam[10]*cam[11])));
      width=Math.max(1,(int)(cam[10]*scale));
      height=Math.max(1,(int)(cam[11]*scale));
    }
    spriteScale=resolution!=null && resizable ?
        width/(float)Math.min(cam[10], Math.sqrt((double)rgb.length*cam[10]/cam[11])) : worldScale;
    targets.width=width;targets.height=height;
    targets.fixedWorld=fixedWorld;
  }

  void release() {
    faceCount = 0;
    Arrays.fill(translucent, null);
    projected = NO_PROJECTED_VERTICES;
  }

  void reset(float x, float y, float height, float yaw, float pitch, float distance) {
    hits.clear();
    overheads.clear();
    partnerIcons = false;
    Arrays.fill(blockDepth, 0);
    overflow = translucentPass = false;
    depthScale = 1;
    targets.clear();
    Arrays.fill(rgb,0,width*this.height,0x242b2a);
    Arrays.fill(depth,0,width*this.height,0);
    clearFaces();
    focusX = x * 128;
    focusY = y * 128;
    eyeHeight = height;
    sy = (float) Math.sin(yaw * ANGLE);
    cy = (float) Math.cos(yaw * ANGLE);
    sp = (float) Math.sin(pitch * ANGLE);
    cp = (float) Math.cos(pitch * ANGLE);
    this.distance = distance;
    povFocal=FOCAL*worldScale; povCenterX=width*.5f; povCenterY=this.height*.5f;
  }

  float fixedScale() { return fixedWorld ? worldScale : 1; }
  float spriteScale() { return spriteScale; }

  float[] spritePoint(float x,float y,float h) {
    float[] p=project(x,y,h);
    if(spriteScale!=1) { p[0]/=spriteScale; p[1]/=spriteScale; }
    return p;
  }

  void healthBar(int x, int y, int fill) {
    if (x < -30 || y < -5 || x >= 16384 || y >= 16384) return;
    int start=Math.round(x*spriteScale), right=Math.min(width,Math.round((x+30)*spriteScale));
    int boundary=Math.max(start+(fill>0?1:0),Math.round((x+fill)*spriteScale));
    int bottom=Math.min(height,Math.round((y+5)*spriteScale));
    for (int row=Math.max(0,Math.round(y*spriteScale));row<bottom;row++)
      for (int col=Math.max(0,start);col<right;col++)
        rgb[row*width+col]=col<boundary?0x00ff00:0xff0000;
  }

  void spritePixel(int x,int y,int color,int alpha) {
    if (x < 0 || y < 0 || x >= 16384 || y >= 16384) return;
    if(spriteScale==1){put(x,y,color,alpha);return;}
    int right=Math.round((x+1)*spriteScale), bottom=Math.round((y+1)*spriteScale);
    for(int py=Math.round(y*spriteScale);py<bottom;py++)
      for(int px=Math.round(x*spriteScale);px<right;px++)put(px,py,color,alpha);
  }

  void setBrightness(double value) {
    double next = Double.isFinite(value) && value > 0 ? value : DEFAULT_BRIGHTNESS;
    if (next == brightness) return;
    brightness = next;
    for (int i = 0; i < palette.length; i++)
      palette[i] = (int) Math.round(255 * Math.pow(i / 255.0, brightness));
  }

  float[] project(float x, float y, float h) {
    float[] point = new float[3];
    project(x, y, h, point);
    return point;
  }

  private void project(float x, float y, float h, float[] out) {
    float dx = x - focusX, dy = y - focusY, up = h - eyeHeight;
    float right = dx * cy + dy * sy, away = dy * cy - dx * sy;
    float z = distance + away * cp - up * sp;
    float vertical = away * sp + up * cp;
    screen(right, vertical, z, out);
    if (out.length > 3) {
      out[3] = right;
      out[4] = vertical;
      out[5] = z;
    }
  }

  private void screen(float right, float vertical, float z, float[] out) {
    if (z < NEAR) {
      out[2] = 0;
      return;
    }
    out[0] = povCenterX + right * povFocal / z;
    out[1] = povCenterY - vertical * povFocal / z;
    out[2] = 1 / z;
  }

  void ground(ReplayGround ground, Map<Integer, Texture> textures) {
    if (translucentPass) return;
    float across = 64 * (Math.abs(cy) + Math.abs(sy) * ReplayGround.RUN) + 1;
    float along = 64 * (Math.abs(sy) + Math.abs(cy) * ReplayGround.RUN) + 1;
    float horizontal = Math.max(povCenterX, width - povCenterX) + 1;
    float vertical = Math.max(povCenterY, height - povCenterY) + 1;
    for (ReplayGround.Strip strip : ground.strips) {
      float dx = strip.x - focusX, dy = strip.y - focusY, up = strip.z - eyeHeight;
      float away = dy * cy - dx * sy;
      float far = distance + away * cp - up * sp + along * Math.abs(cp) + strip.halfHeight * Math.abs(sp) + 1;
      if (far < NEAR || (Math.abs(dx * cy + dy * sy) - across) * povFocal > horizontal * far) continue;
      float extent = along * Math.abs(sp) + strip.halfHeight * Math.abs(cp) + 1;
      if ((Math.abs(away * sp + up * cp) - extent) * povFocal > vertical * far) continue;
      groundFaces(ground, textures, strip.start, strip.end);
    }
  }

  void groundFaces(ReplayGround ground, Map<Integer, Texture> textures, int start, int end) {
    for (int i = start; i < end; i++) {
      ReplayGround.Triangle tile = ground.triangles.get(i);
      float[][] p = tile.points;
      project(p[0][0], p[0][1], p[0][2], a);
      project(p[1][0], p[1][1], p[1][2], b);
      project(p[2][0], p[2][1], p[2][2], c);
      if (ground.map.background && covered(groundFace, 3)) continue;
      Texture texture = tile.texture < 0 ? null : textures.get(tile.texture);
      face(a, b, c, texture == null ? tile.color : tile.light, texture, tile.uv, 0);
    }
  }

  private boolean covered(float[][] points, int count) {
    float x0 = width, x1 = 0, y0 = height, y1 = 0, nearest = 0;
    for (int i = 0; i < count; i++) {
      float[] p = points[i];
      if (p[2] <= 0) return false;
      x0 = Math.min(x0, p[0]);
      y0 = Math.min(y0, p[1]);
      x1 = Math.max(x1, p[0]);
      y1 = Math.max(y1, p[1]);
      nearest = Math.max(nearest, p[2]);
    }
    int stride = (width + 15) >> 4;
    int size = stride * ((height + 15) >> 4);
    if (blockDepth.length < size) blockDepth = new float[size];
    int endX = (Math.min(width, (int) Math.ceil(x1)) - 1) >> 4;
    int endY = (Math.min(height, (int) Math.ceil(y1)) - 1) >> 4;
    for (int y = Math.max(0, (int) y0) >> 4; y <= endY; y++) {
      for (int x = Math.max(0, (int) x0) >> 4; x <= endX; x++) {
        int at = y * stride + x;
        if (blockDepth[at] == 0) blockDepth[at] = farthest(x << 4, y << 4);
        if (blockDepth[at] <= nearest * 1.025f) return false;
      }
    }
    return true;
  }

  private float farthest(int x, int y) {
    float far = Float.MAX_VALUE;
    int limitX = Math.min(x + 16, width), limitY = Math.min(y + 16, height);
    for (int row = y; row < limitY; row++) {
      int end = row * width + limitX;
      for (int j = row * width + x; j < end; j++) {
        float z = depth[j];
        if (z == 0) return -1;
        if (z < far) far = z;
      }
    }
    return far;
  }

  void mesh(ReplayMesh mesh, ReplayMesh tween, float blend, Map<Integer, Texture> textures,
      float x, float y, float h, float yaw, float tilt) {
    mesh(mesh, tween, blend, textures, x, y, h, yaw, tilt, null, null, null, false);
  }

  void crowdMesh(ReplayMesh mesh, ReplayMesh tween, float blend, Map<Integer, Texture> textures,
      float x, float y, float h, float yaw, boolean dense) {
    mesh(mesh, tween, blend, textures, x, y, h, yaw, 0, null, null, null, dense);
  }

  boolean scenery(ReplayMesh mesh, Map<Integer, Texture> textures, float x, float y, float h,
      float yaw, float[][] subject) {
    return mesh(mesh, null, 0, textures, x, y, h, yaw, 0, subject, null, null, false);
  }

  boolean scenery(ReplayMesh mesh, Map<Integer, Texture> textures, float x, float y,
      ReplayGround ground, ReplayLand.TerrainProp prop, float[][] subject) {
    float h = prop.contour < 0 ? ground.surfaceHeight(x, y, prop.bridge) : ground.contourHeight(x, y, prop.bridge);
    return mesh(mesh, null, 0, textures, x, y, h, prop.yaw, 0, subject, ground, prop, false);
  }

  private boolean mesh(ReplayMesh mesh, ReplayMesh tween, float blend, Map<Integer, Texture> textures,
      float x, float y, float h, float yaw, float tilt, float[][] subject,
      ReplayGround ground, ReplayLand.TerrainProp prop, boolean cullBackfaces) {
    project(x * 128, y * 128, h, a);
    float radius = tween == null ? mesh.radius : Math.max(mesh.radius, tween.radius);
    if (prop != null && prop.contour < 0 && a[5] + radius < NEAR - 1) return false;
    float margin = 2 * radius * povFocal * a[2];
    if (a[2] > 0 && (a[0] < -margin || a[0] > width + margin || a[1] < -margin || a[1] > height + margin))
      return false;
    float sin = (float) Math.sin(yaw * ANGLE), cos = (float) Math.cos(yaw * ANGLE);
    float st = (float) Math.sin(tilt), ct = (float) Math.cos(tilt);
    int vertices = mesh.vertexCount();
    if (projected.length < vertices) projected = new float[vertices][6];
    for (int i = 0; i < vertices; i++) {
      int offset = i * 3;
      float vx = mesh.vertices[offset], vy = mesh.vertices[offset + 1], vz = mesh.vertices[offset + 2];
      if (tween != null) {
        vx = mix(vx, tween.vertices[offset], blend);
        vy = mix(vy, tween.vertices[offset + 1], blend);
        vz = mix(vz, tween.vertices[offset + 2], blend);
      }
      float forward = vz * ct + vy * st;
      float worldX = x * 128 + vx * cos + forward * sin;
      float worldY = y * 128 + forward * cos - vx * sin;
      float worldZ = h + vz * st - vy * ct;
      if (prop != null && prop.contour >= 0) {
        float weight = prop.contour == 0 ? 1
            : Math.max(0, 1 + vy * 65536 / (Math.max(1, mesh.height) * prop.contour));
        worldZ += weight * (ground.contourHeight(worldX / 128, worldY / 128, prop.bridge) - h);
      }
      project(worldX, worldY, worldZ, projected[i]);
    }
    if (subject != null && obscuresSubject(mesh, textures, subject)) return true;
    if (prop != null && ground.map.background && covered(projected, vertices)) return false;
    for (int i = 0; i < mesh.faceCount(); i++) {
      float[] p = projected[mesh.a(i)], q = projected[mesh.b(i)], r = projected[mesh.c(i)];
      if (cullBackfaces && p[2] > 0 && q[2] > 0 && r[2] > 0 && determinant(p,q,r) >= 0) continue;
      int alpha = mesh.transparency(i), material = mesh.material(i);
      if (tween != null && mesh.material(i) == tween.material(i) && alpha != tween.transparency(i))
        alpha = Math.round(mix(alpha, tween.transparency(i), blend));
      if ((translucentPass && alpha == 0) || (overflow && alpha != 0)) continue;
      Texture texture = material < 0 ? null : textures.get(material);
      depthScale = 1 + mesh.priority(i) / (128f * NEAR);
      mesh.colors(i, faceColors, tween, blend);
      float[][] uv = mesh.uv(i);
      if (alpha == 0 && texture != null && texture.animated && tween != null && tween.material(i) == material) {
        float[][] next = tween.uv(i);
        for (int j = 0; j < 3; j++) {
          blendedUv[j][0] = mix(uv[j][0], next[j][0], blend);
          blendedUv[j][1] = mix(uv[j][1], next[j][1], blend);
        }
        uv = blendedUv;
      }
      face(p, q, r, faceColors, texture, uv, alpha);
    }
    depthScale = 1;
    return false;
  }

  private boolean obscuresSubject(ReplayMesh mesh, Map<Integer, Texture> textures, float[][] subject) {
    int coverage = 0;
    for (int face = 0; face < mesh.faceCount(); face++) {
      if (mesh.transparency(face) >= 128) continue;
      float[] a = projected[mesh.a(face)], b = projected[mesh.b(face)], c = projected[mesh.c(face)];
      if (a[2] == 0 || b[2] == 0 || c[2] == 0) continue;
      float uX = b[1] - c[1], uY = c[0] - b[0], vX = c[1] - a[1], vY = a[0] - c[0];
      float det = uX * (a[0] - c[0]) + uY * (a[1] - c[1]);
      if (Math.abs(det) < .01f) continue;
      float near = Math.max(a[2], Math.max(b[2], c[2]));
      Texture texture = null;
      boolean checkedTexture = false;
      for (int i = 0; i < subject.length; i++) {
        float[] p = subject[i];
        if ((coverage & (1 << i)) != 0 || p[2] <= 0 || near <= p[2] * 1.02f) continue;
        float dx = p[0] - c[0], dy = p[1] - c[1];
        float u = (uX * dx + uY * dy) / det, v = (vX * dx + vY * dy) / det, w = 1 - u - v;
        if (u < 0 || v < 0 || w < 0) continue;
        float ua = a[2] * u, vb = b[2] * v, wc = c[2] * w, z = ua + vb + wc;
        if (z <= p[2] * 1.02f) continue;
        if (!checkedTexture) {
          int material = mesh.material(face);
          texture = material < 0 ? null : textures.get(material);
          if (texture != null) texture = texture.forTriangle(mesh.uv(face), det);
          checkedTexture = true;
        }
        if (texture != null && sample(texture, mesh.uv(face), ua, vb, wc, z) == 0) continue;
        coverage |= 1 << i;
        if (Integer.bitCount(coverage) >= 2) return true;
      }
    }
    return false;
  }

  private void face(float[] a, float[] b, float[] c, int[] colors, Texture texture,
      float[][] uv, int transparency) {
    if (a[2] > 0 && b[2] > 0 && c[2] > 0) {
      submit(a, b, c, colors, texture, uv, transparency);
    } else if (a[2] > 0 || b[2] > 0 || c[2] > 0) {
      clipFace(a, b, c, colors, texture, uv, transparency);
    }
  }

  private void clipFace(float[] a, float[] b, float[] c, int[] colors, Texture texture,
      float[][] uv, int transparency) {
    float[][] vertices = {a, b, c}, clipped = new float[4][];
    int[] shades = new int[4];
    float[][] coordinates = texture == null ? null : new float[4][];
    int count = 0;
    for (int i = 0; i < 3; i++) {
      int next = (i + 1) % 3;
      float[] from = vertices[i], to = vertices[next];
      boolean inside = from[2] > 0;
      if (inside) {
        clipped[count] = from;
        shades[count] = colors[i];
        if (coordinates != null) coordinates[count] = uv[i];
        count++;
      }
      if (inside != (to[2] > 0)) {
        float t = (NEAR - from[5]) / (to[5] - from[5]);
        float[] point = new float[3];
        screen(mix(from[3], to[3], t), mix(from[4], to[4], t), NEAR, point);
        clipped[count] = point;
        shades[count] = mixColor(colors[i], colors[next], t);
        if (coordinates != null) {
          coordinates[count] = new float[] {mix(uv[i][0], uv[next][0], t), mix(uv[i][1], uv[next][1], t)};
        }
        count++;
      }
    }
    for (int i = 1; i + 1 < count; i++) {
      int[] triangleColors = {shades[0], shades[i], shades[i + 1]};
      float[][] triangleUv = coordinates == null ? null : new float[][] {coordinates[0], coordinates[i], coordinates[i + 1]};
      submit(clipped[0], clipped[i], clipped[i + 1], triangleColors, texture, triangleUv, transparency);
    }
  }

  private void submit(float[] a, float[] b, float[] c, int[] colors, Texture texture,
      float[][] uv, int transparency) {
    if (transparency == 0) {
      triangle(a, b, c, colors, texture, uv, 0);
      return;
    }
    if (overflow || Math.abs(determinant(a, b, c)) < .01f
        || Math.max(a[0], Math.max(b[0], c[0])) <= 0 || Math.min(a[0], Math.min(b[0], c[0])) >= width
        || Math.max(a[1], Math.max(b[1], c[1])) <= 0 || Math.min(a[1], Math.min(b[1], c[1])) >= height) return;
    if (faceCount == MAX_TRANSLUCENT_FACES) {
      if (!translucentPass) {
        overflow = true;
        return;
      }
      drawTranslucentFaces();
    }
    if (translucent[faceCount] == null) translucent[faceCount] = new TranslucentFace();
    translucent[faceCount].actor = targets.current;
    translucent[faceCount].scale = depthScale;
    translucent[faceCount++].set(a, b, c, colors, texture, uv, transparency);
  }

  private void clearFaces() {
    while (faceCount > 0) {
      TranslucentFace face = translucent[--faceCount];
      face.texture = null;
      face.uv = null;
    }
  }

  boolean repeatForTransparency() {
    if (!overflow) return false;
    clearFaces();
    overflow = false;
    translucentPass = true;
    targets.repeat();
    return true;
  }

  void drawTranslucentFaces() {
    byte previous = targets.current;
    float savedScale = depthScale;
    Arrays.sort(translucent, 0, faceCount, Comparator.comparingDouble(TranslucentFace::reciprocalDepth));
    for (int i = 0; i < faceCount; i++) {
      TranslucentFace face = translucent[i];
      targets.current = face.actor;
      depthScale = face.scale;
      triangle(face.a, face.b, face.c, face.colors, face.texture, face.uv, face.transparency);
    }
    targets.current = previous;
    depthScale = savedScale;
    clearFaces();
  }

  private static float determinant(float[] a, float[] b, float[] c) {
    return (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1]);
  }

  private void triangle(float[] a, float[] b, float[] c, int[] colors, Texture texture,
      float[][] uv, int transparency) {
    byte[] pick = targets.hasActors() ? targets.pixels : null;
    byte tag = targets.current;
    float det = determinant(a, b, c);
    if (Math.abs(det) < .01f) return;
    int minX = Math.max(0, (int) Math.floor(Math.min(a[0], Math.min(b[0], c[0]))));
    int maxX = Math.min(width, (int) Math.ceil(Math.max(a[0], Math.max(b[0], c[0]))));
    int minY = Math.max(0, (int) Math.floor(Math.min(a[1], Math.min(b[1], c[1]))));
    int maxY = Math.min(height, (int) Math.ceil(Math.max(a[1], Math.max(b[1], c[1]))));
    if (minX >= maxX || minY >= maxY) return;
    float du = (b[1] - c[1]) / det, dv = (c[1] - a[1]) / det;
    float duY = (c[0] - b[0]) / det, dvY = (a[0] - c[0]) / det;
    if (texture != null) texture = texture.forTriangle(uv, det);
    boolean ownsU = transparency == 0 || ownsEdge(b, c, det);
    boolean ownsV = transparency == 0 || ownsEdge(c, a, det);
    boolean ownsW = transparency == 0 || ownsEdge(a, b, det);
    float xx = minX + .5f - c[0];
    int ca = colors[0], cb = colors[1], cc = colors[2];
    boolean flat = ca == cb && cb == cc;
    int flatLit = flat && texture == null ? shade(ca) : 0;
    float alpha = transparency / 256f;
    float az = a[2], bz = b[2], cz = c[2];
    for (int y = minY; y < maxY; y++) {
      float yy = y + .5f - c[1];
      float u = xx * du + yy * duY, v = xx * dv + yy * dvY;
      for (int x = minX, i = y * width + x; x < maxX; x++, i++, u += du, v += dv) {
        if (u < -.0001f || !ownsU && u <= .0001f) {
          if (du <= 0) break;
          continue;
        }
        if (v < -.0001f || !ownsV && v <= .0001f) {
          if (dv <= 0) break;
          continue;
        }
        float w = 1 - u - v;
        if (w < -.0001f || !ownsW && w <= .0001f) {
          if (du >= 0 && dv >= 0) break;
          continue;
        }
        float ua = az * u, vb = bz * v, wc = cz * w, z = ua + vb + wc;
        float depthWithPriority = z * depthScale;
        if (depthWithPriority <= depth[i]) continue;
        int lit;
        if (texture != null) {
          int pixel = sample(texture, uv, ua, vb, wc, z);
          if (pixel == 0) continue;
          lit = darken(pixel, light(ca, cb, cc, 0, u, v, w) / 128);
        } else if (flat) lit = flatLit;
        else lit = shade(ReplayGround.rgb(light(ca, cb, cc, 16, u, v, w), light(ca, cb, cc, 8, u, v, w),
            light(ca, cb, cc, 0, u, v, w)));
        if (transparency == 0) {
          depth[i] = depthWithPriority;
          rgb[i] = lit;
          if (pick != null) pick[i] = tag;
        } else {
          if (tag != 0 && transparency < 224) pick[i] = tag;
          rgb[i] = mixColor(lit, rgb[i], alpha);
        }
      }
    }
  }

  private static boolean ownsEdge(float[] start, float[] end, float det) {
    float dy = end[1] - start[1], dx = end[0] - start[0];
    return det > 0 ? dy > 0 || dy == 0 && dx < 0 : dy < 0 || dy == 0 && dx > 0;
  }

  private static int mixColor(int a, int b, float t) {
    return ReplayGround.rgb(mix(a >> 16 & 255, b >> 16 & 255, t), mix(a >> 8 & 255, b >> 8 & 255, t),
        mix(a & 255, b & 255, t));
  }

  private int sample(Texture texture, float[][] uv, float a, float b, float c, float depth) {
    return texture.sample((a * uv[0][0] + b * uv[1][0] + c * uv[2][0]) / depth,
        (a * uv[0][1] + b * uv[1][1] + c * uv[2][1]) / depth, textureTime);
  }

  private int shade(int rgb) {
    return palette[rgb >> 16 & 255] << 16 | palette[rgb >> 8 & 255] << 8 | palette[rgb & 255];
  }

  private static float light(int a, int b, int c, int shift, float u, float v, float w) {
    return (a >> shift & 255) * u + (b >> shift & 255) * v + (c >> shift & 255) * w;
  }

  void contactShadow(ReplayGround ground, float x, float y) {
    if (translucentPass) return;
    float[] center = groundPoint(ground, x + .12f, y + .10f);
    float[] px = groundPoint(ground, x + .60f, y + .10f), py = groundPoint(ground, x + .12f, y + .48f);
    if (center[2] <= 0 || px[2] <= 0 || py[2] <= 0) return;
    float ax = px[0] - center[0], ay = px[1] - center[1], bx = py[0] - center[0], by = py[1] - center[1];
    float det = ax * by - ay * bx;
    if (Math.abs(det) < .5f) return;
    float rx = (float) Math.hypot(ax, bx), ry = (float) Math.hypot(ay, by);
    int x0 = Math.max(0, (int) Math.floor(center[0] - rx)), x1 = Math.min(width, (int) Math.ceil(center[0] + rx));
    int y0 = Math.max(0, (int) Math.floor(center[1] - ry)), y1 = Math.min(height, (int) Math.ceil(center[1] + ry));
    for (int j = y0; j < y1; j++) {
      for (int i = x0; i < x1; i++) {
        int offset = j * width + i;
        float dx = i + .5f - center[0], dy = j + .5f - center[1];
        float u = (by * dx - bx * dy) / det, v = (ax * dy - ay * dx) / det;
        float falloff = 1 - u * u - v * v;
        if (depth[offset] > 0 && falloff > 0) rgb[offset] = darken(rgb[offset], 1 - .39f * falloff * falloff);
      }
    }
  }

  private float[] groundPoint(ReplayGround ground, float x, float y) {
    return project(x * 128, y * 128, ground.height(x, y));
  }

  private static int darken(int rgb, float light) {
    return ReplayGround.rgb((rgb >> 16 & 255) * light, (rgb >> 8 & 255) * light, (rgb & 255) * light);
  }

  void dot(float[] point, int radius, int color) {
    if (translucentPass) return;
    if (point[2] <= 0) return;
    radius = Math.max(1, Math.round(radius*spriteScale));
    for (int y = -radius; y <= radius; y++) {
      for (int x = -radius; x <= radius; x++) {
        if (x * x + y * y > radius * radius) continue;
        int px = (int) point[0] + x, py = (int) point[1] + y;
        if (px < 0 || py < 0 || px >= width || py >= height) continue;
        put(px, py, color, 255);
        if (targets.current != 0) targets.pixels[py * width + px] = targets.current;
      }
    }
  }

  void put(int x, int y, int color, int alpha) {
    if (x < 0 || y < 0 || x >= width || y >= height) return;
    int i = y * width + x;
    if (alpha >= 255) {
      rgb[i] = color;
    } else {
      int old = rgb[i], value = 0;
      for (int shift = 0; shift <= 16; shift += 8)
        value |= (((old >> shift & 255) * (255 - alpha) + (color >> shift & 255) * alpha + 127) / 255) << shift;
      rgb[i] = value;
    }
  }
}
