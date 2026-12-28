// Adaptive snapshot interpolation + capped velocity dead-reckoning for smooth RPG/shooter movement.
"use strict";

class Follower {
    constructor(x, y, z, a) {
        this.x = x; this.y = y; this.z = z; this.a = a;
        this.tx = x; this.ty = y; this.tz = z; this.ta = a;
        this.vx = 0; this.vy = 0; this.vz = 0;
        this.ageMs = 0;
        this.hasPrev = false;
    }

    target(x, y, z, a) {
        const dtSec = this.ageMs > 15 && this.ageMs < 450 ? (this.ageMs / 1000) : 0;
        if (this.hasPrev && dtSec > 0) {
            const dx = x - this.tx;
            const dy = y - this.ty;
            const dz = z - this.tz;
            const dist = Math.hypot(dx, dy, dz);
            if (dist < 450) {
                const maxV = 950;
                const nvx = Math.max(-maxV, Math.min(maxV, dx / dtSec));
                const nvy = Math.max(-maxV, Math.min(maxV, dy / dtSec));
                const nvz = Math.max(-maxV, Math.min(maxV, dz / dtSec));
                this.vx = this.vx * 0.45 + nvx * 0.55;
                this.vy = this.vy * 0.45 + nvy * 0.55;
                this.vz = this.vz * 0.45 + nvz * 0.55;
            } else {
                this.vx = 0; this.vy = 0; this.vz = 0;
            }
        } else {
            this.vx = 0; this.vy = 0; this.vz = 0;
        }
        this.tx = x; this.ty = y; this.tz = z; this.ta = a;
        this.ageMs = 0;
        this.hasPrev = true;
    }

    jump() {
        this.x = this.tx; this.y = this.ty; this.z = this.tz; this.a = this.ta;
        this.vx = 0; this.vy = 0; this.vz = 0;
        this.ageMs = 0;
    }

    distance() {
        return Math.hypot(this.tx - this.x, this.ty - this.y, this.tz - this.z);
    }

    /// dt in ms; adapts smoothing tau to live network jitter and uses capped velocity prediction (<=110ms)
    step(dt, tau = 85, jumpAt = 900) {
        const safeDt = Math.max(0, Math.min(250, dt || 0));
        this.ageMs += safeDt;

        if (this.distance() > jumpAt) {
            this.jump();
            return true;
        }

        const jitterBoost = Math.max(0, Math.min(75, (Follower.netJitterMs || 0) * 1.1));
        const effTau = Math.max(55, tau + jitterBoost);

        // Short capped dead-reckoning between packets (max 110ms, damped after 180ms without packet)
        let gx = this.tx, gy = this.ty, gz = this.tz;
        if (this.ageMs > 0 && this.ageMs < 240) {
            const extrapSec = Math.min(this.ageMs, 110) / 1000;
            const damp = this.ageMs > 120 ? Math.max(0, 1 - (this.ageMs - 120) / 120) : 1;
            gx += this.vx * extrapSec * damp;
            gy += this.vy * extrapSec * damp;
            gz += this.vz * extrapSec * damp;
        }

        const k = 1 - Math.exp(-safeDt / effTau);
        const ox = this.x, oy = this.y, oz = this.z, oa = this.a;
        this.x += (gx - this.x) * k;
        this.y += (gy - this.y) * k;
        this.z += (gz - this.z) * k;
        this.a += angleDiff(this.a, this.ta) * k;

        if (this.ageMs >= 160 && Math.hypot(this.tx - this.x, this.ty - this.y, this.tz - this.z) < 0.6) {
            this.x = this.tx; this.y = this.ty; this.z = this.tz;
            this.vx = 0; this.vy = 0; this.vz = 0;
        }
        return ox !== this.x || oy !== this.y || oz !== this.z || oa !== this.a;
    }
}

Follower.netJitterMs = 0;

/// The shortest turn from a to b in degrees, from -180 to 180
function angleDiff(a, b) {
    let d = (b - a) % 360;
    if (d > 180) d -= 360;
    if (d < -180) d += 360;
    return d;
}

module.exports = { Follower, angleDiff };
