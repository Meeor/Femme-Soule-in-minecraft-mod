// Intersect incoming light with the three stained-glass arches on the back wall.
float windowLight(vec3 point) {
    float z = point.z + 4.5;
    vec2 pane = point.xy + vec2(.29,.48)*z;
    float center = clamp(round(pane.x/6.),-1.,1.)*6.;
    float side = abs(center)/6.;
    float u = (pane.x-center)/mix(2.28,1.33,side);
    float base = smoothstep(.78,1.14,pane.y);
    float crown = mix(3.62,3.03,side)+1.42*sqrt(max(0.,1.-u*u));
    float arch = base*(1.-smoothstep(.86,1.04,abs(u)))*(1.-smoothstep(crown-.18,crown+.12,pane.y));
    float upright = smoothstep(.065,.21,abs(fract((pane.x-center)*1.32+.5)-.5));
    float shelf = smoothstep(.045,.14,abs(fract(pane.y*1.04)-.5));
    return arch * mix(.27,1.,upright*shelf) * smoothstep(-.8,.1,z) * (1.-smoothstep(7.,12.,z));
}

vec3 lightTavern(vec3 scene, vec2 uv, float depth, float time) {
    if (RoomEye.w == 0. || RoomEye.z > 11. || depth < .0001) return scene;
    float ndcDepth = RoomEye.w > 0. ? depth : depth*2.-1.;
    vec4 homogeneous = InvViewProjection * vec4(uv*2.-1.,ndcDepth,1.);
    if (abs(homogeneous.w) < .00001) return scene;
    vec3 displacement = homogeneous.xyz / homogeneous.w;
    float distanceToSurface = length(displacement);
    if (distanceToSurface < .35) return scene;
    vec3 surface = RoomEye.xyz + displacement;
    float room = 1.-smoothstep(6.,10.,RoomEye.z);
    float path = min(distanceToSurface,12.);
    vec3 stepVector = displacement * (path / (distanceToSurface*7.));
    vec3 samplePos = RoomEye.xyz + .5*stepVector;
    float mist = 0.;
    for (int i=0; i<7; ++i) {
        float drift = .78 + .22*sin(samplePos.x*1.8+samplePos.y*.7 -time*.48)*sin(samplePos.z*2.1+time*.36);
        mist += windowLight(samplePos)*drift;
        samplePos += stepVector;
    }
    mist = 1.-exp(-.095*path*mist/7.);
    // Checker tiles receive a stronger rose patch. Uprights and shelves interrupt it.
    float floorBand = 1.-smoothstep(.045,.23,abs(surface.y));
    float lit = windowLight(surface);
    float bounce = (.12+.50*floorBand)*lit;
    float glass = (1.-smoothstep(.7,1.7,abs(surface.z+4.65))) *
                  windowLight(vec3(surface.xy,-4.4));
    vec3 colored = scene * vec3(.90,.76,.90)
                 + mist*vec3(.76,.15,.47)
                 + bounce*vec3(.62,.15,.39) * (.22+.78*scene)
                 + glass*vec3(.30,.045,.19);
    return mix(scene,colored,room);
}
