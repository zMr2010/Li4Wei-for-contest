#include "tracked_hands.hpp"

#include <algorithm>
#include <array>
#include <cassert>
#include <cstddef>
#include <limits>

namespace {
using Point = std::array<float, 3>;
using Joints = std::array<float, XR_HAND_JOINT_COUNT_EXT * 3>;
constexpr float missing = std::numeric_limits<float>::quiet_NaN();

void joint(Joints& joints, int index, const Point& point) {
    std::copy(point.begin(), point.end(), joints.begin() + index * 3);
}

Point joint(const Joints& joints, int index) {
    return {joints[index * 3], joints[index * 3 + 1], joints[index * 3 + 2]};
}

Joints openHand(float x, float mirror = 1.f) {
    Joints joints;
    joints.fill(missing);
    const auto point = [=](float lateral, float height, float depth) -> Point {
        return {x + lateral * mirror, 1.3f + height, depth - .4f};
    };
    const auto finger = [&](int base, float lateral, float length) {
        joint(joints, base, point(lateral, 0.f, -.075f));
        joint(joints, base + 1, point(lateral, -.006f, -.075f - length * .45f));
        joint(joints, base + 2, point(lateral, -.009f, -.075f - length * .76f));
        joint(joints, base + 3, point(lateral, -.012f, -.075f - length));
    };
    joint(joints, XR_HAND_JOINT_WRIST_EXT, point(0.f, 0.f, 0.f));
    joint(joints, XR_HAND_JOINT_THUMB_METACARPAL_EXT, point(.025f, 0.f, -.022f));
    joint(joints, XR_HAND_JOINT_THUMB_PROXIMAL_EXT, point(.047f, 0.f, -.038f));
    joint(joints, XR_HAND_JOINT_THUMB_DISTAL_EXT, point(.055f, 0.f, -.055f));
    joint(joints, XR_HAND_JOINT_THUMB_TIP_EXT, point(.062f, .002f, -.068f));
    finger(XR_HAND_JOINT_INDEX_PROXIMAL_EXT, .033f, .074f);
    finger(XR_HAND_JOINT_MIDDLE_PROXIMAL_EXT, .010f, .084f);
    finger(XR_HAND_JOINT_RING_PROXIMAL_EXT, -.013f, .075f);
    finger(XR_HAND_JOINT_LITTLE_PROXIMAL_EXT, -.032f, .058f);
    return joints;
}

bool includes(const TrackedHandsMesh& mesh, const Point& point) {
    return std::any_of(mesh.vertices(), mesh.vertices() + mesh.vertexCount(), [&](const auto& vertex) {
        return point == Point{vertex.position.x, vertex.position.y, vertex.position.z};
    });
}

void checkMesh(const TrackedHandsMesh& mesh) {
    assert(mesh.indexCount() % 3 == 0);
    for (std::size_t i = 0; i < mesh.indexCount(); ++i) {
        assert(mesh.indices()[i] < mesh.vertexCount());
    }
    for (std::size_t i = 0; i < mesh.vertexCount(); ++i) {
        const auto& vertex = mesh.vertices()[i];
        assert(vertex.position.finite());
        assert(vertex.color[0] == vertex.color[1] && vertex.color[1] == vertex.color[2]);
        assert(vertex.color[3] == 255);
    }
}
}

int main() {
    TrackedHandsMesh mesh;
    const auto left = openHand(-.3f, -1.f);
    auto right = openHand(.3f);
    const auto leftTip = joint(left, XR_HAND_JOINT_INDEX_TIP_EXT);
    const auto rightTip = joint(right, XR_HAND_JOINT_INDEX_TIP_EXT);

    mesh.addHand(left.data());
    const auto oneHandVertexCount = mesh.vertexCount();
    const auto oneHandIndexCount = mesh.indexCount();
    const auto oneHandLayout = mesh.indexLayout();
    assert(oneHandVertexCount > 0 && oneHandIndexCount > 0);
    assert(includes(mesh, leftTip) && !includes(mesh, rightTip));
    mesh.addHand(right.data());
    assert(mesh.vertexCount() == oneHandVertexCount * 2 && mesh.indexCount() == oneHandIndexCount * 2);
    assert(includes(mesh, leftTip) && includes(mesh, rightTip));
    checkMesh(mesh);

    mesh.clear();
    assert(mesh.vertexCount() == 0 && mesh.indexCount() == 0);
    mesh.addHand(right.data());
    assert(mesh.indexLayout() == oneHandLayout);
    mesh.clear();

    // Loss of an unrelated finger and one index joint still leaves a usable fingertip.
    joint(right, XR_HAND_JOINT_RING_PROXIMAL_EXT, {missing, missing, missing});
    joint(right, XR_HAND_JOINT_INDEX_INTERMEDIATE_EXT, {missing, missing, missing});
    mesh.addHand(right.data());
    assert(includes(mesh, rightTip));
    assert(mesh.vertexCount() < oneHandVertexCount && mesh.indexCount() < oneHandIndexCount);
    assert(mesh.indexLayout() != oneHandLayout);
    checkMesh(mesh);

    mesh.clear();
    joint(right, XR_HAND_JOINT_INDEX_TIP_EXT, {missing, missing, missing});
    mesh.addHand(right.data());
    assert(mesh.vertexCount() == 0 && mesh.indexCount() == 0);

    auto collapsed = openHand(0.f);
    const auto base = joint(collapsed, XR_HAND_JOINT_INDEX_PROXIMAL_EXT);
    joint(collapsed, XR_HAND_JOINT_LITTLE_PROXIMAL_EXT, {base[0] + 1e-7f, base[1], base[2]});
    mesh.addHand(collapsed.data());
    assert(mesh.vertexCount() == 0 && mesh.indexCount() == 0);
}
