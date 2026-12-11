vec3 passageColor(vec2 p, float time) {
    float r = max(length(p), .003);
    float twist = .16*sin(time*.76 + log(r)*1.18);
    vec2 q = mat2(cos(twist),-sin(twist),sin(twist),cos(twist))*p;
    float shell = mix(max(abs(q.x)*.86,abs(q.y)), r, .42+.20*sin(time*1.25-r*3.));
    float distancePhase = log(max(shell,.004))*2.55 + time*1.12;
    float rings = abs(fract(distancePhase)-.5);
    float line = 1.-smoothstep(.012,.027+fwidth(distancePhase),rings);
    float angle = atan(q.y,q.x);
    float spokes = abs(sin(angle*16.+.35*sin(log(r)*3.-time)));
    float spokesInk = (1.-smoothstep(.018,.07+fwidth(angle)*8.,spokes))*.29;
    float gateRing = .145+.023*sin(time*.82);
    float halo = exp(-abs(r-gateRing)*43.);
    vec3 shade = mix(vec3(.043,.011,.055),vec3(.18,.034,.115),clamp(r,0.,1.));
    vec3 light = mix(vec3(.65,.19,.44),vec3(.96,.64,.76),halo);
    return shade + (line*.29+spokesInk*.82+halo*.68)*light;
}

