package com.project200.data.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import okhttp3.Interceptor
import javax.inject.Named

@Module
@InstallIn(SingletonComponent::class)
abstract class ExerciseSyncInterceptorModule {
    @Multibinds
    @Named("exerciseSyncInterceptorContributions")
    abstract fun exerciseSyncInterceptors(): Set<Interceptor>
}

@Module
@InstallIn(SingletonComponent::class)
object ExerciseSyncInterceptorListModule {
    @Provides
    @Named("exerciseSyncInterceptors")
    fun provideExerciseSyncInterceptors(
        @Named("exerciseSyncInterceptorContributions")
        contributions: Set<@JvmSuppressWildcards Interceptor>,
    ): List<Interceptor> = contributions.sortedBy { it::class.java.name }
}
