#pragma once

#include <openxr/openxr.h>

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <optional>

class TrackedHandsMesh {
    struct Vec3 {
        float x, y, z;

        Vec3 operator+(Vec3 rhs) const { return {x + rhs.x, y + rhs.y, z + rhs.z}; }
        Vec3 operator-(Vec3 rhs) const { return {x - rhs.x, y - rhs.y, z - rhs.z}; }
        Vec3 operator*(float factor) const { return {x * factor, y * factor, z * factor}; }
        float dot(Vec3 rhs) const { return x * rhs.x + y * rhs.y + z * rhs.z; }
        Vec3 cross(Vec3 rhs) const {
            return {y * rhs.z - z * rhs.y, z * rhs.x - x * rhs.z, x * rhs.y - y * rhs.x};
        }
        bool finite() const { return std::isfinite(x) && std::isfinite(y) && std::isfinite(z); }
    };

public:
    struct Vertex {
        Vec3 position;
        std::array<std::uint8_t, 4> color;
    };
    using Index = std::uint16_t;

    void clear() {
        vertexCount_ = 0;
        indexCount_ = 0;
        indexLayout_ = 0;
        pieceCount_ = 0;
    }

    // OpenXR positions in XR_HAND_JOINT_*_EXT order with NaN for untracked positions.
    void addHand(const float* joints) {
        const auto wrist = joint(joints, XR_HAND_JOINT_WRIST_EXT);
        const auto middle = joint(joints, XR_HAND_JOINT_MIDDLE_PROXIMAL_EXT);
        const auto index = joint(joints, XR_HAND_JOINT_INDEX_PROXIMAL_EXT);
        const auto little = joint(joints, XR_HAND_JOINT_LITTLE_PROXIMAL_EXT);
        if (!joint(joints, XR_HAND_JOINT_THUMB_TIP_EXT).finite() ||
            !joint(joints, XR_HAND_JOINT_INDEX_TIP_EXT).finite()) return;
        const auto forward = direction(middle - wrist);
        if (!forward) return;
        const auto span = index - little;
        const auto across = perpendicular(span, *forward);
        if (!across) return;
        const auto up = forward->cross(*across);
        const float width = span.dot(*across);
        if (width < 1e-6f) return;
        const float scale = std::clamp(width / .064f, .70f, 1.35f);
        const auto knuckles = (index + little) * .5f;
        const auto cuff = wrist - *forward * (.019f * scale);
        const auto heel = wrist + *forward * (.005f * scale);
        const auto palm = wrist * .39f + knuckles * .61f;
        const auto end = knuckles + *forward * (.009f * scale);
        const std::array<Index, maxRings> rings{
            ring(cuff, *across, up, .023f * scale, .010f * scale, .49f),
            ring(cuff + *forward * (.004f * scale), *across, up, .025f * scale, .011f * scale, .51f),
            ring(wrist, *across, up, .026f * scale, .014f * scale, .52f),
            ring(heel, *across, up, .027f * scale, .0155f * scale, .55f),
            ring(palm, *across, up, width * .58f, .017f * scale, .55f),
            ring(end, *across, up, width * .56f, .010f * scale, .54f),
        };
        const auto front = vertex(cuff, *forward * -1.f, .49f);
        const auto back = vertex(end, *forward, .54f);
        connect(rings, rings.size(), front, back);

        finger(joints, XR_HAND_JOINT_THUMB_METACARPAL_EXT, .011f * scale, up);
        finger(joints, XR_HAND_JOINT_INDEX_PROXIMAL_EXT, .009f * scale, up);
        finger(joints, XR_HAND_JOINT_MIDDLE_PROXIMAL_EXT, .0095f * scale, up);
        finger(joints, XR_HAND_JOINT_RING_PROXIMAL_EXT, .0085f * scale, up);
        finger(joints, XR_HAND_JOINT_LITTLE_PROXIMAL_EXT, .007f * scale, up);
    }

    const Vertex* vertices() const { return vertices_.data(); }
    const Index* indices() const { return indices_.data(); }
    std::size_t vertexCount() const { return vertexCount_; }
    std::size_t indexCount() const { return indexCount_; }
    std::uint64_t indexLayout() const { return indexLayout_; }

private:
    static constexpr std::size_t sides = 12;
    static constexpr std::size_t maxRings = 6;
    static constexpr std::size_t maxPieces = 2 * 6;
    static_assert(maxRings < 8 && maxPieces * 3 <= 64);
    static constexpr std::array<std::array<float, 2>, sides> circle{{
        {1.f, 0.f}, {.8660254f, .5f}, {.5f, .8660254f}, {0.f, 1.f},
        {-.5f, .8660254f}, {-.8660254f, .5f}, {-1.f, 0.f}, {-.8660254f, -.5f},
        {-.5f, -.8660254f}, {0.f, -1.f}, {.5f, -.8660254f}, {.8660254f, -.5f},
    }};
    static constexpr Vec3 light{.36f, .82f, .44f};
    std::array<Vertex, maxPieces * (maxRings * sides + 2)> vertices_;
    std::array<Index, maxPieces * sides * maxRings * 6> indices_;
    std::array<std::uint8_t, maxPieces> cachedRings_{};
    std::size_t pieceCount_ = 0;
    std::size_t vertexCount_ = 0;
    std::size_t indexCount_ = 0;
    std::uint64_t indexLayout_ = 0;

    static Vec3 joint(const float* positions, int index) {
        const float* point = positions + index * 3;
        return {point[0], point[1], point[2]};
    }

    static std::optional<Vec3> direction(Vec3 value) {
        const float lengthSquared = value.dot(value);
        if (!std::isfinite(lengthSquared) || lengthSquared <= 1e-14f) return std::nullopt;
        return value * (1.f / std::sqrt(lengthSquared));
    }

    static std::optional<Vec3> perpendicular(Vec3 vector, Vec3 axis) {
        return direction(vector - axis * vector.dot(axis));
    }

    void finger(const float* positions, int base, float radius, Vec3 palmUp) {
        const auto root = joint(positions, base);
        const auto tip = joint(positions, base + 3);
        if (!root.finite() || !tip.finite()) return;

        std::array<Vec3, 4> points{root};
        std::size_t count = 1;
        for (int offset : {1, 2}) {
            const auto point = joint(positions, base + offset);
            const auto displacement = point - points[count - 1];
            const float distanceSquared = displacement.dot(displacement);
            if (std::isfinite(distanceSquared) && distanceSquared > 1e-8f) points[count++] = point;
        }
        const auto lastBone = tip - points[count - 1];
        const float lastLengthSquared = lastBone.dot(lastBone);
        if (!std::isfinite(lastLengthSquared) || lastLengthSquared <= 1e-8f) return;
        const float lastLength = std::sqrt(lastLengthSquared);
        const auto tipAxis = lastBone * (1.f / lastLength);
        points[count] = tip;

        std::array<Index, maxRings> rings;
        std::size_t ringCount = 0;
        constexpr std::array<float, 3> jointTaper{1.f, .91f, .73f};
        auto roll = palmUp;
        auto profile = [&](Vec3 center, Vec3 axis, float taper, float shade) {
            auto across = perpendicular(roll, axis);
            if (!across) across = perpendicular(palmUp, axis);
            if (!across) {
                const Vec3 reference = std::abs(axis.x) < .8f ? Vec3{1.f, 0.f, 0.f} : Vec3{0.f, 1.f, 0.f};
                across = perpendicular(reference, axis);
            }
            roll = *across;
            rings[ringCount++] = ring(center, roll, axis.cross(roll), radius * taper * .88f, radius * taper, shade);
        };
        for (std::size_t i = 0; i < count; ++i) {
            const auto before = points[i == 0 ? 0 : i - 1];
            const auto after = points[i + 1];
            const auto axis = direction(after - before).value_or(tipAxis);
            if (i == 1) {
                const auto bone = points[i] - before;
                const float length = std::sqrt(bone.dot(bone));
                const auto alongBone = bone * (1.f / length);
                const float inset = std::min(radius * .34f, length * .22f);
                profile(points[i] - alongBone * inset, alongBone, .83f, .515f);
            }
            profile(points[i], axis, jointTaper[i], .55f);
        }
        const float tipInset = std::min(radius * .73f, lastLength * .48f);
        profile(tip - tipAxis * tipInset, tipAxis, .59f, .56f);
        profile(tip - tipAxis * (tipInset * .40f), tipAxis, .41f, .56f);
        const auto rootAxis = direction(root - points[1]).value_or(tipAxis * -1.f);
        const auto front = vertex(root, rootAxis, .55f);
        // Poke and pinch use this same tracked point at the visible end of the mesh.
        const auto back = vertex(tip, tipAxis, .56f);
        connect(rings, ringCount, front, back);
    }

    Index vertex(Vec3 position, Vec3 normal, float baseShade) {
        const auto shade = static_cast<std::uint8_t>(255.f * std::clamp(baseShade + .16f * normal.dot(light), 0.f, 1.f) + .5f);
        const auto index = static_cast<Index>(vertexCount_++);
        vertices_[index] = {position, {shade, shade, shade, 255}};
        return index;
    }

    Index ring(Vec3 center, Vec3 across, Vec3 up, float width, float height, float shade) {
        const auto start = static_cast<Index>(vertexCount_);
        for (const auto& pair : circle) {
            const auto radial = across * (width * pair[0]) + up * (height * pair[1]);
            const auto normal = across * (height * pair[0]) + up * (width * pair[1]);
            vertex(center + radial, *direction(normal), shade);
        }
        return start;
    }

    void triangle(Index a, Index b, Index c) {
        indices_[indexCount_++] = a;
        indices_[indexCount_++] = b;
        indices_[indexCount_++] = c;
    }

    void connect(const std::array<Index, maxRings>& rings, std::size_t count, Index front, Index back) {
        indexLayout_ = (indexLayout_ << 3) | count;
        // Reuse the matching prefix of the previous index buffer. Each tube has
        // (count - 1) quad strips plus two triangle fans, one at each end.
        const auto piece = pieceCount_++;
        if (cachedRings_[piece] == count) {
            indexCount_ += count * sides * 6;
            return;
        }
        // Losing a joint can shift every later vertex and index offset.
        cachedRings_[piece] = static_cast<std::uint8_t>(count);
        std::fill(cachedRings_.begin() + pieceCount_, cachedRings_.end(), 0);
        for (std::size_t i = 1; i < count; ++i) {
            for (std::size_t side = 0; side < sides; ++side) {
                const auto next = (side + 1) % sides;
                triangle(rings[i - 1] + side, rings[i - 1] + next, rings[i] + next);
                triangle(rings[i - 1] + side, rings[i] + next, rings[i] + side);
            }
        }
        cap(rings.front(), front, true);
        cap(rings[count - 1], back, false);
    }

    void cap(Index start, Index middle, bool reverse) {
        for (std::size_t side = 0; side < sides; ++side) {
            const auto next = (side + 1) % sides;
            triangle(middle, start + (reverse ? next : side), start + (reverse ? side : next));
        }
    }
};
