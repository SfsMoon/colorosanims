package io.github.colorosanims.physics;

/**
 * One damped-harmonic-oscillator channel, stepped with the exact closed-form solution.
 *
 * <p>Matches the ColorOS launcher spring ({@code k8a}/{@code h8a}): mass = 1, stiffness k,
 * damping ratio ζ, rest when both |velocity| and |displacement| drop under thresholds derived
 * from the channel's minimum visible change ({@code value = |mvc * 0.75|},
 * {@code velocity = value * 62.5}). Each channel can start after its own delay.</p>
 */
public final class Spring {

    public final String name;

    private double stiffness = 200;
    private double dampingRatio = 1;

    private float value;
    private float velocity;   // units per second
    private float target;

    private float valueThreshold;
    private float velocityThreshold;

    private long remainingDelayMs;
    private boolean running;

    public Spring(String name, float minVisibleChange) {
        this.name = name;
        setMinVisibleChange(minVisibleChange);
    }

    public Spring setMinVisibleChange(float minVisibleChange) {
        valueThreshold = Math.abs(minVisibleChange * 0.75f);
        velocityThreshold = valueThreshold * 62.5f;
        return this;
    }

    public Spring setConfig(float stiffness, float dampingRatio) {
        if (stiffness <= 0) throw new IllegalArgumentException(name + ": stiffness must be > 0");
        if (dampingRatio < 0) throw new IllegalArgumentException(name + ": damping must be >= 0");
        this.stiffness = stiffness;
        this.dampingRatio = dampingRatio;
        return this;
    }

    public void start(float from, float to, float startVelocity, long delayMs) {
        value = from;
        target = to;
        velocity = startVelocity;
        remainingDelayMs = Math.max(0, delayMs);
        running = true;
        settleIfAtRest();
    }

    /** Moves the rest position while keeping the current value and velocity (used for retarget / reverse). */
    public void retarget(float to) {
        target = to;
        running = true;
        settleIfAtRest();
    }

    /**
     * Value and velocity {@code dtMs} from now without moving the channel (ColorOS {@code k8a.a(frameMs)}, used by
     * {@code copyNextAnimState} so the next animation starts on the next frame's state).
     *
     * @param out {@code out[0]} = value, {@code out[1]} = velocity
     */
    public void predict(long dtMs, float[] out) {
        final float v0 = value, vel0 = velocity, t0 = target;
        final long d0 = remainingDelayMs;
        final boolean r0 = running;
        step(dtMs);
        out[0] = value;
        out[1] = velocity;
        value = v0;
        velocity = vel0;
        target = t0;
        remainingDelayMs = d0;
        running = r0;
    }

    /** Jumps straight to the rest position. */
    public void finish() {
        value = target;
        velocity = 0;
        remainingDelayMs = 0;
        running = false;
    }

    /**
     * Advances the channel.
     *
     * @return {@code true} while the channel is still moving (or waiting for its delay).
     */
    public boolean step(long dtMs) {
        if (!running) return false;
        if (remainingDelayMs > 0) {
            remainingDelayMs -= dtMs;
            if (remainingDelayMs >= 0) return true;
            dtMs = -remainingDelayMs;
            remainingDelayMs = 0;
        }
        if (dtMs <= 0) return true;

        final double t = dtMs / 1000.0;
        final double x0 = value - target;
        final double v0 = velocity;
        final double w0 = Math.sqrt(stiffness);
        final double z = dampingRatio;
        final double x;
        final double v;

        if (z > 1.0) {
            // over-damped
            final double s = w0 * Math.sqrt(z * z - 1.0);
            final double gPlus = -z * w0 + s;
            final double gMinus = -z * w0 - s;
            final double b = (gMinus * x0 - v0) / (gMinus - gPlus);
            final double a = x0 - b;
            final double ePlus = Math.exp(gPlus * t);
            final double eMinus = Math.exp(gMinus * t);
            x = a * eMinus + b * ePlus;
            v = a * gMinus * eMinus + b * gPlus * ePlus;
        } else if (z == 1.0) {
            // critically damped
            final double a = x0;
            final double b = v0 + w0 * x0;
            final double e = Math.exp(-w0 * t);
            x = (a + b * t) * e;
            v = (b - w0 * (a + b * t)) * e;
        } else {
            // under-damped: this is where the ColorOS overshoot comes from
            final double wd = w0 * Math.sqrt(1.0 - z * z);
            final double cosC = x0;
            final double sinC = (z * w0 * x0 + v0) / wd;
            final double e = Math.exp(-z * w0 * t);
            final double cos = Math.cos(wd * t);
            final double sin = Math.sin(wd * t);
            x = e * (cosC * cos + sinC * sin);
            v = -z * w0 * x + e * (-wd * cosC * sin + wd * sinC * cos);
        }

        value = (float) (target + x);
        velocity = (float) v;
        settleIfAtRest();
        return running;
    }

    private void settleIfAtRest() {
        if (remainingDelayMs <= 0
                && Math.abs(velocity) < velocityThreshold
                && Math.abs(value - target) < valueThreshold) {
            finish();
        }
    }

    public float getValue() { return value; }
    public float getVelocity() { return velocity; }
    public float getTarget() { return target; }
    public boolean isRunning() { return running; }

    @Override
    public String toString() {
        return name + "{v=" + value + " -> " + target + ", vel=" + velocity
                + ", k=" + stiffness + ", z=" + dampingRatio + ", run=" + running + "}";
    }
}
